package com.synsenetwork.sunflower.client.render.upscale;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.dlss.DlssLibrary;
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
 * <p>Takes no memory while it is off.
 */
public final class Upscaler implements AutoCloseable {
    /** DLSS clears the picture before it writes to it, which the last flag is for. */
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT
            | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT;

    private final SunflowerVulkanContext ctx;
    private final Choices<UpscalerKind, Upscaling> upscalings;
    /** What the last frame asked for, which {@link #context} is for if there is one. */
    private @Nullable Request request;
    /** {@code null} while off, together with the picture. */
    private Upscaling.@Nullable Context context;
    private @Nullable SunflowerImage picture;
    private Upscaling.@Nullable Size traced;
    /** Whether the next frame has nothing to do with those before. */
    private boolean restarts;
    private boolean closed;

    /** @param mode {@code null} for none */
    private record Request(UpscalerKind kind, @Nullable UpscalingMode mode, int pictureWidth, int pictureHeight) {
    }

    /** @param ngx NVIDIA's, which DLSS shares with its frame generation */
    public Upscaler(SunflowerVulkanContext ctx, Ngx ngx) {
        this.ctx = ctx;
        this.upscalings = new Choices<>(UpscalerKind.class, "upscaling", kind -> switch (kind) {
            case FSR_4 -> FsrUpscaling.load(ctx, FsrVersion.FSR_4);
            case FSR_3 -> FsrUpscaling.load(ctx, FsrVersion.FSR_3);
            case DLSS -> DlssUpscaling.superResolution(ctx, ngx);
            case DLSS_RAY_RECONSTRUCTION -> DlssUpscaling.rayReconstruction(ctx, ngx);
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
     */
    public void beginFrame(UpscalerKind kind, @Nullable UpscalingMode mode, int pictureWidth, int pictureHeight) {
        Request request = new Request(kind, mode, pictureWidth, pictureHeight);
        boolean isSame = request.equals(this.request);
        this.request = request;
        if (!isSame) {
            this.upscalings.retry(kind);
        }

        Upscaling upscaling = mode == null || mode == UpscalingMode.OFF ? null : this.upscalings.get(kind);
        if (upscaling == null) {
            this.release();
            return;
        }

        if (isSame && this.context != null) {
            return;
        }

        this.release();
        try {
            this.traced = upscaling.tracedSize(mode, pictureWidth, pictureHeight);
            this.context = upscaling.createContext(mode, this.traced, pictureWidth, pictureHeight);
        } catch (IllegalStateException e) {
            this.upscalings.giveUp(kind, e);
            return;
        }

        this.picture = new SunflowerImage(this.ctx, "upscaled scene light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT,
                pictureWidth, pictureHeight, USAGE);
        this.restarts = true;
        Sunflower.LOGGER.info("{} upscales {}x{} to {}x{}", kind, this.traced.width(), this.traced.height(),
                pictureWidth, pictureHeight);
    }

    /**
     * Whether the frame is to be traced at {@link #tracedWidth} by {@link #tracedHeight} and handed to {@link #record}.
     */
    public boolean isActive() {
        return this.context != null;
    }

    /** Whether it smooths the light of that frame too, see {@link Upscaling#denoises}. */
    public boolean denoises() {
        return this.context != null && this.upscalings.get(this.request.kind).denoises();
    }

    public int tracedWidth() {
        return this.traced.width();
    }

    public int tracedHeight() {
        return this.traced.height();
    }

    /** Keeps the next frame from being compared to the last one, which showed another world. */
    public void resetHistory() {
        this.restarts = true;
    }

    /**
     * Vendor barriers order the upscaling after the scene and before the next use of the picture.
     *
     * @return the scene's linear light at the size of the picture
     */
    public SunflowerImage record(VkCommandBuffer cb, FrameTargets targets, FrameView view) {
        this.ctx.barriers.aroundVendorCommands(cb);
        DlssLibrary.Guides guides = !view.reconstructed() ? null : new DlssLibrary.Guides(
                targets.image(Target.GUIDE_DIFFUSE_ALBEDO), targets.image(Target.GUIDE_SPECULAR_ALBEDO),
                targets.image(Target.GUIDE_NORMAL_ROUGHNESS), targets.image(Target.GUIDE_SPECULAR_MOTION));
        try {
            this.context.record(cb, new Upscaling.Frame(targets.sceneLight(), targets.image(Target.DEPTH),
                    targets.image(Target.PICTURE_MOTION), guides, this.picture, view.camera(), view.jitter(),
                    view.frameMs(), this.restarts));
        } catch (IllegalStateException e) {
            // This frame's picture is lost. The next one is traced in full again.
            this.upscalings.giveUp(this.request.kind, e);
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
