package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.fsr.FsrVersion;
import com.synsenetwork.sunflower.client.natives.Choices;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.hdr.HdrOutput;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

import java.util.Objects;

/**
 * Makes the pictures between the last frame and this one with the {@link FrameGeneration} that the settings name, from
 * the two finished pictures and from where the traced surfaces moved. {@link FramePresenter} shows them before the
 * frame itself.
 *
 * <p>{@link #request} says what the settings ask for. A frame then comes in three steps: {@link #beginFrame} once it is
 * known what the display gets to see, {@link #keepWorldPicture} before vanilla draws what stays in place on screen,
 * which the network must not move with the world behind, and {@link #record} for each picture when the frame is
 * finished. {@link #endWorld} tells the frames apart.
 *
 * <p>Takes no memory while it is off. Render thread only.
 */
public final class FrameGenerator implements AutoCloseable {
    /** Positions go to the vendors as floats, which get too coarse far from where they are counted from. */
    private static final double MAX_ANCHOR_DISTANCE = 4096;

    /** What the frame that is being drawn shows of the world. */
    private record Scene(SunflowerImage depth, SunflowerImage motion, CameraView view, float frameMs) {
    }

    /** @param colorSpace of the swapchain */
    private record Request(FrameGeneratorKind kind, int pictureWidth, int pictureHeight, int colorSpace) {
    }

    private final SunflowerVulkanContext ctx;
    private final HdrOutput hdr;
    private final Choices<FrameGeneratorKind, FrameGeneration> generations;
    /** What {@link #context} is for if there is one, {@code null} while the setting is off. */
    private @Nullable Request request;
    private @Nullable FrameGeneratorKind lastGenerated;
    /** {@code null} while off, together with the images. */
    private FrameGeneration.@Nullable Context context;
    private @Nullable SunflowerImage between;
    /** The frame as the network is to move it: the world alone, see {@link #keepWorldPicture}. */
    private @Nullable SunflowerImage worldPicture;
    /** {@code null} from the last {@link #record} of a frame to the next {@link #beginFrame}. */
    private @Nullable Scene scene;
    /** Whether {@link #worldPicture} got the picture of {@link #scene} since the last {@link #endWorld}. */
    private boolean keptWorldPicture;
    /** Whether it holds that picture and the frame isn't over. */
    private boolean hasWorldPicture;
    /** Where the camera positions that the vendors get are counted from. */
    private Vec3 anchor = Vec3.ZERO;
    private long frameNumber;
    /** Whether the next frame has nothing to do with those before. */
    private boolean restarts = true;
    private boolean closed;

    /**
     * @param ngx NVIDIA's, which its frame generation shares with DLSS
     * @param hdr what makes the pictures for an HDR display, which the vendors then get in place of vanilla's
     */
    public FrameGenerator(SunflowerVulkanContext ctx, Ngx ngx, HdrOutput hdr) {
        this.ctx = ctx;
        this.hdr = hdr;
        this.generations = new Choices<>(FrameGeneratorKind.class, "frame generation", kind -> switch (kind) {
            case FSR_4 -> FsrFrameGeneration.load(ctx, FsrVersion.FSR_4);
            case FSR_3 -> FsrFrameGeneration.load(ctx, FsrVersion.FSR_3);
            case DLSS -> DlssFrameGeneration.load(ctx, ngx);
        });
    }

    /**
     * What the settings ask for, before anything else in a frame. One that has failed at something else tries again.
     *
     * @param kind {@code null} for none
     */
    public void request(@Nullable FrameGeneratorKind kind, int pictureWidth, int pictureHeight) {
        Request request = kind == null
                ? null : new Request(kind, pictureWidth, pictureHeight, this.hdr.display.colorSpace());
        if (Objects.equals(request, this.request)) {
            return;
        }

        this.release();
        this.request = request;
        if (kind != null) {
            this.generations.retry(kind);
        }
    }

    /** Whether frames can be generated with it at all. */
    public boolean isAvailable(FrameGeneratorKind kind) {
        return this.generations.get(kind) != null;
    }

    public String status(FrameGeneratorKind kind) {
        return this.generations.status(kind, FrameGeneration::version);
    }

    /**
     * Loads it if it wasn't.
     *
     * @return why the machine can't run it, for the player, or {@code null} if it can
     */
    public @Nullable String whyNot(FrameGeneratorKind kind) {
        return this.generations.whyNot(kind);
    }

    /** As {@link #whyNot(FrameGeneratorKind)}, for so many frames on screen per traced one. */
    public @Nullable String whyNot(FrameGeneratorKind kind, int multiplier) {
        String reason = this.whyNot(kind);
        if (reason != null || multiplier - 1 <= this.maxPictures(kind)) {
            return reason;
        }
        return kind.getDisplayName().getString() + " makes " + (this.maxPictures(kind) + 1) + "x at most here";
    }

    /** How many pictures it can make between two frames here. Only if {@link #isAvailable}. */
    public int maxPictures(FrameGeneratorKind kind) {
        return this.generations.get(kind).maxPictures();
    }

    /**
     * Readies the {@link #request requested} one for a frame. Has to come before the command buffer that writes the
     * two images.
     *
     * @param depth   of the picture that vanilla's main target is going to show, and as large: reverse-Z
     * @param motion  of the same picture and size: where each pixel was in the frame before minus where it is, in UV
     * @param view    where the display sees the frame from
     * @param frameMs elapsed milliseconds of the traced frame, capped after a pause
     */
    public void beginFrame(SunflowerImage depth, SunflowerImage motion, CameraView view, float frameMs) {
        this.scene = null;
        this.keptWorldPicture = false;
        this.hasWorldPicture = false;
        FrameGeneration generation = this.generations.get(this.request.kind);
        if (generation == null) {
            this.release();
            return;
        }

        if (this.context != null || this.create(generation, this.request)) {
            this.scene = new Scene(depth, motion, view, frameMs);
        }
    }

    /** @return whether it worked */
    private boolean create(FrameGeneration generation, Request request) {
        int pictureWidth = request.pictureWidth;
        int pictureHeight = request.pictureHeight;
        // As vanilla's main target, or as HdrOutput encodes it for the display.
        boolean hdr = request.colorSpace != KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
        int format = hdr ? VK12.VK_FORMAT_R16G16B16A16_SFLOAT : VK12.VK_FORMAT_R8G8B8A8_UNORM;
        this.between = new SunflowerImage(this.ctx, "generated frame", format, pictureWidth, pictureHeight,
                VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        // The vendors copy it to keep it as the last picture.
        this.worldPicture = new SunflowerImage(this.ctx, "world picture", format, pictureWidth, pictureHeight,
                VK12.VK_IMAGE_USAGE_SAMPLED_BIT
                        | (hdr ? VK12.VK_IMAGE_USAGE_STORAGE_BIT : VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                        | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        try {
            this.context = generation.createContext(pictureWidth, pictureHeight, this.worldPicture);
        } catch (IllegalStateException e) {
            this.generations.giveUp(request.kind, e);
            this.release();
            return false;
        }

        this.restarts = true;
        Sunflower.LOGGER.info("{} generates frames of {}x{}", request.kind, pictureWidth, pictureHeight);
        return true;
    }

    /** Keeps the next frame from being compared to the last one, which showed something else. */
    public void resetHistory() {
        this.lastGenerated = null;
        this.restarts = true;
    }

    /** The last completed dispatch, as this frame is generated only after F3 has been drawn. */
    public @Nullable FrameGeneratorKind lastGenerated() {
        return this.lastGenerated;
    }

    /**
     * The last generated picture, with row 0 at the bottom of the screen, or {@code null} if there is none. The next
     * frame writes over it.
     */
    public @Nullable SunflowerImage generatedPicture() {
        return this.lastGenerated == null ? null : this.between;
    }

    /** Whether {@link #keepWorldPicture} has a picture to keep for the frame that is being drawn. */
    public boolean isGenerating() {
        return this.scene != null;
    }

    /**
     * Once vanilla's main target shows all of the world and nothing of what stays in place on screen: copies it as
     * what the network is to move, encoded like the finished frame for an HDR display. Everything else that the
     * finished frame shows, the network takes from there as it is. Only if {@link #isGenerating}. The caller has to
     * order it after vanilla's draws. What is drawn on the main target next is ordered after this.
     *
     * @return a view of the copy for the hands to draw over, or {@code VK_NULL_HANDLE} with HDR, whose copy is no
     * picture of the main target
     */
    public long keepWorldPicture(VkCommandBuffer cb, long mainColorImage, long mainColorView) {
        this.keptWorldPicture = true;
        if (this.hdr.display.isHdr()) {
            this.hdr.encode(cb, mainColorImage, mainColorView, this.worldPicture);
            this.ctx.barriers.encodingToOverlay(cb);
            return VK12.VK_NULL_HANDLE;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
            region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.extent().set(this.worldPicture.width, this.worldPicture.height, 1);

            VK12.vkCmdCopyImage(cb, mainColorImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
                    this.worldPicture.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
        }
        this.ctx.barriers.copyToOverlay(cb);
        return this.worldPicture.view;
    }

    /**
     * Every frame once the world is drawn, and also if there was none. A scene whose picture didn't come since the
     * last call belongs to a frame that was never shown, and its images may be gone by now.
     */
    public void endWorld() {
        this.hasWorldPicture = this.keptWorldPicture;
        this.keptWorldPicture = false;
        if (!this.hasWorldPicture) {
            this.lastGenerated = null;
            this.scene = null;
            // The next picture has no frame before it that it could lie between.
            this.restarts = true;
        }
    }

    /** Whether {@link #record} has pictures to make for this frame, whose finished picture has this size. */
    public boolean isReady(int pictureWidth, int pictureHeight) {
        return this.scene != null && this.request.colorSpace == this.hdr.display.colorSpace() && this.hasWorldPicture
                && this.between.width == pictureWidth && this.between.height == pictureHeight;
    }

    /** For a frame that can't get its pictures after all. The next ones then have nothing to lie between. */
    public void skipFrame() {
        this.lastGenerated = null;
        this.scene = null;
        this.restarts = true;
    }

    /**
     * Makes one of the pictures of a frame that {@link #isReady}, which all come in order. The frame generation orders
     * itself after dispatches and transfers, but the caller has to order it after vanilla's draws, and what it does
     * with the picture after this. The next one overwrites it.
     *
     * @param finishedPicture the frame with everything on it: vanilla's main target, or what {@code HdrOutput} made
     *                        of it for an HDR display
     * @param index           which one, from 1 for the earliest
     * @param count           how many this frame gets
     * @return {@code null} if the frame generation has failed on this frame
     */
    public @Nullable SunflowerImage record(VkCommandBuffer cb, long finishedPicture, int index, int count) {
        Scene traced = this.scene;
        if (traced == null) {
            return null;
        }
        if (index == 1) {
            this.frameNumber++;
            if (traced.view().camera().distanceTo(this.anchor) > MAX_ANCHOR_DISTANCE) {
                this.anchor = traced.view().camera();
                this.restarts = true;
            }
        }

        try {
            this.context.record(cb, new FrameGeneration.Frame(this.frameNumber, index, count, traced.depth(),
                    traced.motion(), traced.view(), this.anchor, traced.frameMs(), finishedPicture, this.between,
                    this.request.colorSpace, this.hdr.display.peakNits(), this.restarts));
        } catch (IllegalStateException e) {
            this.skipFrame();
            this.generations.giveUp(this.request.kind, e);
            return null;
        }

        this.lastGenerated = this.request.kind;
        if (index == count) {
            this.scene = null;
            this.restarts = false;
        }
        this.ctx.profiler.mark(cb, Section.GENERATION, "frame generation");
        return this.between;
    }

    public long imageBytes() {
        return this.between == null ? 0 : this.between.sizeBytes + this.worldPicture.sizeBytes;
    }

    /** Frees the frame generation's state and the images, as when the setting is off. */
    public void release() {
        this.lastGenerated = null;
        this.scene = null;
        if (this.between == null) {
            return;
        }

        if (this.context != null) {
            FrameGeneration.Context finished = this.context;
            this.ctx.queueForDestroy(finished::destroy);
        }
        this.between.close();
        this.worldPicture.close();
        this.context = null;
        this.between = null;
        this.worldPicture = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
    }
}
