package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.fsr.FsrFrameGenerationLibrary;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

import java.lang.foreign.MemorySegment;

/**
 * Makes the picture halfway between the last frame and this one with AMD's FSR frame generation, from the two finished
 * pictures and from where the traced surfaces moved. {@link FramePresenter} shows it before the frame itself.
 *
 * <p>A frame comes in three steps: {@link #beginFrame} once it is known what is traced, {@link #keepPictureWithoutHud}
 * before vanilla draws its HUD, which the network must not move with the world behind, and {@link #record} when the
 * picture is finished.
 *
 * <p>An experiment: only for devices that were created with {@code RayTracingFeatures.FSR_4} and
 * {@code FSR_4_FRAME_GENERATION}, and only with the library of {@code FsrFrameGenerationLibrary}. Takes no memory while
 * it is off. Render thread only.
 */
public final class FrameGenerator implements AutoCloseable {
    /** That of vanilla's main target. */
    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R8G8B8A8_UNORM;
    /** Positions go to the network as floats, which get too coarse far from where they are counted from. */
    private static final double MAX_ANCHOR_DISTANCE = 4096;

    /** What was traced for the frame that is being drawn. */
    private record Scene(SunflowerImage depth, SunflowerImage motion, CameraView view) {
    }

    private final SunflowerVulkanContext ctx;
    /** {@code null} if there is nothing to generate with. */
    private final @Nullable FsrFrameGenerationLibrary library;
    /** FSR's own state for one pair of sizes. {@code null} while off, together with the images. */
    private @Nullable MemorySegment context;
    private @Nullable SunflowerImage between;
    private @Nullable SunflowerImage withoutHud;
    private int tracedWidth;
    private int tracedHeight;
    /** {@code null} from {@link #record} to the next {@link #beginFrame}. */
    private @Nullable Scene scene;
    /** Whether {@link #withoutHud} holds the picture of {@link #scene}. */
    private boolean hasPictureWithoutHud;
    /** Where the camera positions that the network gets are counted from. */
    private Vec3 anchor = Vec3.ZERO;
    private long frameNumber;
    /** Whether the next frame has nothing to do with those before. */
    private boolean restarts = true;
    /** Whether FSR has turned the device down, or failed on it. */
    private boolean failed;
    private boolean closed;

    public FrameGenerator(SunflowerVulkanContext ctx) {
        this.ctx = ctx;

        var capabilities = ctx.vkDevice().getCapabilities();
        if (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8
                || !capabilities.VK_EXT_shader_image_atomic_int64) {
            Sunflower.LOGGER.info("No FSR frame generation: the device lacks what its network needs");
            this.library = null;
            return;
        }

        FsrFrameGenerationLibrary loaded = null;
        try {
            loaded = FsrFrameGenerationLibrary.load();
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.info("No FSR frame generation: {}", e.getMessage());
        }
        this.library = loaded;
    }

    /** Whether frames can be generated at all. */
    public boolean isAvailable() {
        return this.library != null && !this.failed;
    }

    /**
     * Readies FSR for a frame whose picture is as large as vanilla's main target. Has to come before the frame's
     * command buffer.
     *
     * @param depth  {@code Target.DEPTH}
     * @param motion {@code Target.MOTION_VECTORS}
     * @param view   what both were traced for, which the picture has to show too
     * @return whether a picture is going to be generated
     */
    public boolean beginFrame(int pictureWidth, int pictureHeight, SunflowerImage depth, SunflowerImage motion,
                              CameraView view) {
        this.scene = null;
        this.hasPictureWithoutHud = false;
        if (!this.isAvailable()) {
            return false;
        }

        boolean fits = this.between != null
                && this.between.width == pictureWidth && this.between.height == pictureHeight
                && this.tracedWidth == depth.width && this.tracedHeight == depth.height;
        if (!fits && !this.create(pictureWidth, pictureHeight, depth.width, depth.height)) {
            return false;
        }

        this.scene = new Scene(depth, motion, view);
        return true;
    }

    private boolean create(int pictureWidth, int pictureHeight, int tracedWidth, int tracedHeight) {
        this.release();
        try {
            this.context = this.library.createContext(this.ctx.vkDevice(), tracedWidth, tracedHeight, pictureWidth,
                    pictureHeight);
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.error("FSR frame generation stays off", e);
            this.failed = true;
            return false;
        }

        this.between = new SunflowerImage(this.ctx, "generated frame", PICTURE_FORMAT, pictureWidth, pictureHeight,
                VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        // FSR copies it to keep it as the last picture.
        this.withoutHud = new SunflowerImage(this.ctx, "frame without HUD", PICTURE_FORMAT, pictureWidth,
                pictureHeight, VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT
                        | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        this.library.configure(this.context, this.withoutHud);
        this.tracedWidth = tracedWidth;
        this.tracedHeight = tracedHeight;
        this.restarts = true;
        Sunflower.LOGGER.info("FSR generates frames of {}x{} from {}x{}", pictureWidth, pictureHeight, tracedWidth,
                tracedHeight);
        return true;
    }

    /** Keeps the next frame from being compared to the last one, which showed something else. */
    public void resetHistory() {
        this.restarts = true;
    }

    /**
     * Copies vanilla's main target as it is before the HUD. Every frame, traced or not: a scene that got here before
     * was never shown, and its images may be gone by now.
     */
    public void keepPictureWithoutHud(long mainColorImage) {
        if (this.hasPictureWithoutHud) {
            this.scene = null;
        }
        if (this.scene == null) {
            // The next picture has no frame before it that it could lie between.
            this.restarts = true;
            return;
        }

        this.ctx.runTransient(cb -> {
            // Vanilla has just drawn its overlays there.
            this.ctx.barriers.full(cb);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var region = VkImageCopy.calloc(1, stack);
                region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.extent().set(this.withoutHud.width, this.withoutHud.height, 1);

                VK12.vkCmdCopyImage(cb, mainColorImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
                        this.withoutHud.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
            }
        });
        this.hasPictureWithoutHud = true;
    }

    /** Whether {@link #record} has a picture to make for this frame, whose finished picture has this size. */
    public boolean isReady(int pictureWidth, int pictureHeight) {
        return this.scene != null && this.hasPictureWithoutHud
                && this.between.width == pictureWidth && this.between.height == pictureHeight;
    }

    /** For a frame that can't be shown twice after all. The next picture then has nothing to lie between. */
    public void skipFrame() {
        this.scene = null;
        this.restarts = true;
    }

    /**
     * Only if {@link #isReady}. FSR orders itself after dispatches and transfers, but the caller has to order it after
     * vanilla's draws, and what it does with the picture after this.
     *
     * @param mainColorImage vanilla's main target with everything on it
     * @return the picture that belongs before this frame's, or {@code null} if FSR has failed
     */
    public @Nullable SunflowerImage record(VkCommandBuffer cb, long mainColorImage) {
        Scene traced = this.scene;
        this.scene = null;

        try {
            var camera = this.camera(traced.view());
            this.frameNumber++;
            this.library.prepare(this.context, cb, this.frameNumber, traced.depth(), traced.motion(), camera,
                    this.restarts);
            this.library.generate(this.context, cb, this.frameNumber, mainColorImage, this.between, this.restarts);
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.error("FSR frame generation stays off", e);
            this.failed = true;
            return null;
        }

        this.restarts = false;
        this.ctx.profiler.mark(cb, "frame generation");
        return this.between;
    }

    /**
     * FSR's camera has a plain perspective projection and looks along +z with +y towards row 0 of the images. Ours
     * have row 0 at the bottom of the screen, so its y axis is our down.
     */
    private FsrFrameGenerationLibrary.Camera camera(CameraView view) {
        if (view.camera().distanceTo(this.anchor) > MAX_ANCHOR_DISTANCE) {
            this.anchor = view.camera();
            this.restarts = true;
        }

        Matrix4f worldToView = view.worldToView(this.anchor);
        Vector3f right = worldToView.getRow(0, new Vector3f());
        Vector3f down = worldToView.getRow(1, new Vector3f()).negate();
        Vector3f position = view.camera().subtract(this.anchor).toVector3f().add(view.eye());

        // Vanilla's reverse-Z projection: depth is near * (far - z) / ((far - near) * z).
        Matrix4f viewToClip = view.worldToClip().mul(view.viewToWorld(), new Matrix4f());
        float nearDistance = viewToClip.m32() / (viewToClip.m22() + 1);
        float farDistance = viewToClip.m32() / viewToClip.m22();
        float verticalAngle = 2 * (float) Math.atan(1 / viewToClip.m11());
        return new FsrFrameGenerationLibrary.Camera(position, right, down, view.forward(), nearDistance, farDistance,
                verticalAngle);
    }

    public long imageBytes() {
        return this.between == null ? 0 : this.between.sizeBytes + this.withoutHud.sizeBytes;
    }

    /** Frees FSR's state and the images, as when the setting is off. */
    public void release() {
        this.scene = null;
        if (this.context == null) {
            return;
        }

        // FSR doesn't wait for the GPU itself.
        MemorySegment finished = this.context;
        this.ctx.queueForDestroy(() -> this.library.destroyContext(finished));
        this.between.close();
        this.withoutHud.close();
        this.context = null;
        this.between = null;
        this.withoutHud = null;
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
