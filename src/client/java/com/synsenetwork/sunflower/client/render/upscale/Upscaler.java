package com.synsenetwork.sunflower.client.render.upscale;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.fsr.FsrVersion;
import com.synsenetwork.sunflower.client.natives.Choices;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Makes the scene's linear light at the size of the picture from a frame that was traced smaller, with the
 * {@link Upscaling} that the settings name. That smooths edges too, so it takes the place of
 * {@code TemporalAntiAliasingPass}.
 *
 * <p>An experiment. Takes no memory while it is off.
 */
public final class Upscaler implements AutoCloseable {
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
    private static final float NANOS_PER_SECOND = 1e9f;

    private final SunflowerVulkanContext ctx;
    private final Choices<UpscalerKind, Upscaling> upscalings;
    /** Whose {@link #context} it is. */
    private @Nullable UpscalerKind kind;
    /** {@code null} while off, together with the picture. */
    private Upscaling.@Nullable Context context;
    private @Nullable SunflowerImage picture;
    private int tracedWidth;
    private int tracedHeight;
    /** Whether the next frame has nothing to do with those before. */
    private boolean restarts;
    private long lastRecordNanos;
    private boolean closed;

    /** @param ngx NVIDIA's, which DLSS shares with its frame generation */
    public Upscaler(SunflowerVulkanContext ctx, Ngx ngx) {
        this.ctx = ctx;
        this.upscalings = new Choices<>(UpscalerKind.class, "upscaling", kind -> switch (kind) {
            case FSR_4 -> FsrUpscaling.load(ctx, FsrVersion.FSR_4);
            case FSR_3 -> FsrUpscaling.load(ctx, FsrVersion.FSR_3);
            case DLSS -> DlssUpscaling.load(ctx, ngx);
        });
    }

    public String status(UpscalerKind kind) {
        return this.upscalings.status(kind, Upscaling::version);
    }

    /**
     * Loads it if it wasn't.
     *
     * @return why the machine can't run it, for the player, or {@code null} if it can
     */
    public @Nullable String whyNot(UpscalerKind kind) {
        return this.upscalings.whyNot(kind);
    }

    /**
     * Readies the upscaling for a frame, or releases it. Has to come before the frame's command buffer.
     *
     * @param mode {@code null} for none
     * @return whether the frame is to be traced at {@link #tracedWidth} by {@link #tracedHeight} and handed to
     *         {@link #record}
     */
    public boolean beginFrame(UpscalerKind kind, @Nullable UpscalingMode mode, int pictureWidth, int pictureHeight) {
        Upscaling upscaling = mode == null || mode == UpscalingMode.OFF ? null : this.upscalings.get(kind);
        if (upscaling == null) {
            this.release();
            return false;
        }

        // Rounded down, as the vendors do themselves.
        float ratio = upscaling.ratio(mode);
        int width = Math.max((int) (pictureWidth / ratio), 1);
        int height = Math.max((int) (pictureHeight / ratio), 1);
        if (this.kind == kind && this.picture != null
                && this.picture.width == pictureWidth && this.picture.height == pictureHeight
                && this.tracedWidth == width && this.tracedHeight == height) {
            return true;
        }

        this.release();
        try {
            this.context = upscaling.createContext(mode, width, height, pictureWidth, pictureHeight);
        } catch (IllegalStateException e) {
            this.upscalings.giveUp(kind, e);
            return false;
        }

        this.kind = kind;
        this.picture = new SunflowerImage(this.ctx, "upscaled scene light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT,
                pictureWidth, pictureHeight, USAGE);
        this.tracedWidth = width;
        this.tracedHeight = height;
        this.restarts = true;
        Sunflower.LOGGER.info("{} upscales {}x{} to {}x{}", kind, width, height, pictureWidth, pictureHeight);
        return true;
    }

    public int tracedWidth() {
        return this.tracedWidth;
    }

    public int tracedHeight() {
        return this.tracedHeight;
    }

    /** Keeps the next frame from being compared to the last one, which showed another world. */
    public void resetHistory() {
        this.restarts = true;
    }

    /**
     * The upscaling orders itself after what was recorded before. The caller has to order what it does with the
     * picture after this.
     *
     * @return the scene's linear light at the size of the picture
     */
    public SunflowerImage record(VkCommandBuffer cb, int frame, FrameTargets targets, FrameView view) {
        long now = System.nanoTime();
        float frameSeconds = (now - this.lastRecordNanos) / NANOS_PER_SECOND;
        this.lastRecordNanos = now;

        this.ctx.barriers.aroundVendorCommands(cb);
        try {
            this.context.record(cb, new Upscaling.Frame(targets.color(frame), targets.image(Target.DEPTH),
                    targets.image(Target.MOTION_VECTORS), this.picture, view.camera(), view.jitter(), frameSeconds,
                    this.restarts));
        } catch (IllegalStateException e) {
            // This frame's picture is lost. The next one is traced in full again.
            this.upscalings.giveUp(this.kind, e);
        }
        this.ctx.barriers.aroundVendorCommands(cb);

        this.restarts = false;
        this.ctx.profiler.mark(cb, Section.UPSCALING, "upscaling");
        return this.picture;
    }

    public long imageBytes() {
        return this.picture == null ? 0 : this.picture.sizeBytes;
    }

    public void release() {
        if (this.context == null) {
            return;
        }

        Upscaling.Context finished = this.context;
        this.ctx.queueForDestroy(finished::destroy);
        this.picture.close();
        this.context = null;
        this.picture = null;
        this.kind = null;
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
