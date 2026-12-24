package com.synsenetwork.sunflower.client.render.upscale;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.dlss.DlssLibrary;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * NVIDIA's DLSS Super Resolution or Ray Reconstruction, on devices that were created with
 * {@code RayTracingFeatures.DLSS}. NATIVE is DLAA. This implementation has never run. See {@code DlssLibrary} and
 * {@code docs/limitations.md}.
 */
final class DlssUpscaling implements Upscaling {
    /** DLSS's Balanced mode traces 58 % of the width, where AMD's traces 59 %. Its other ratios are AMD's. */
    private static final float BALANCED_RATIO = 1.724f;
    /**
     * DLSS takes the jitter as how far the picture moved, like FSR: the other way from where the rays went, by our
     * reading of its guide. {@code -Dsunflower.dlssFlipJitter=true} hands it where the rays went instead, for a tester
     * whose still pictures shimmer.
     */
    private static final float JITTER_SIGN = Boolean.getBoolean("sunflower.dlssFlipJitter") ? 1 : -1;

    private final SunflowerVulkanContext ctx;
    private final DlssLibrary library;

    private DlssUpscaling(SunflowerVulkanContext ctx, DlssLibrary library) {
        this.ctx = ctx;
        this.library = library;
    }

    /** @throws IllegalStateException if the GPU, the driver or the files can't run DLSS */
    static DlssUpscaling superResolution(SunflowerVulkanContext ctx, Ngx ngx) {
        return new DlssUpscaling(ctx, DlssLibrary.superResolution(ngx));
    }

    /** @throws IllegalStateException if the GPU, the driver or the files can't run Ray Reconstruction */
    static DlssUpscaling rayReconstruction(SunflowerVulkanContext ctx, Ngx ngx) {
        return new DlssUpscaling(ctx, DlssLibrary.rayReconstruction(ngx));
    }

    @Override
    public boolean denoises() {
        return this.library.denoises();
    }

    @Override
    public float ratio(UpscalingMode mode) {
        return mode == UpscalingMode.BALANCED ? BALANCED_RATIO : mode.ratio;
    }

    @Override
    public Context createContext(UpscalingMode mode, int tracedWidth, int tracedHeight, int pictureWidth,
                                 int pictureHeight) {
        DlssLibrary.Quality quality = switch (mode) {
            case OFF, NATIVE -> DlssLibrary.Quality.DLAA;
            case QUALITY -> DlssLibrary.Quality.QUALITY;
            case BALANCED -> DlssLibrary.Quality.BALANCED;
            case PERFORMANCE -> DlssLibrary.Quality.PERFORMANCE;
            case ULTRA_PERFORMANCE -> DlssLibrary.Quality.ULTRA_PERFORMANCE;
        };

        // Only for the log: DLSS takes any traced size, and ours come from the same ratios.
        try {
            DlssLibrary.RenderSizes suggested = this.library.renderSizes(quality, pictureWidth, pictureHeight);
            Sunflower.LOGGER.info("DLSS suggests {}x{} (from {}x{} to {}x{}) for {} at {}x{}; tracing {}x{}",
                    suggested.width(), suggested.height(), suggested.minWidth(), suggested.minHeight(),
                    suggested.maxWidth(), suggested.maxHeight(), quality, pictureWidth, pictureHeight, tracedWidth,
                    tracedHeight);
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.info("DLSS suggests no size: {}", e.getMessage());
        }

        // The command buffer has to be ended and submitted even if NGX fails.
        DlssLibrary.Feature[] created = new DlssLibrary.Feature[1];
        IllegalStateException[] failure = new IllegalStateException[1];
        this.ctx.runTransient(cb -> {
            try {
                created[0] = this.library.create(this.ctx.vkDevice(), cb, quality, tracedWidth, tracedHeight,
                        pictureWidth, pictureHeight);
            } catch (IllegalStateException e) {
                failure[0] = e;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }

        DlssLibrary.Feature feature = created[0];
        return new Context() {
            @Override
            public void record(VkCommandBuffer cb, Frame frame) {
                DlssUpscaling.this.library.evaluate(feature, cb, frame.color(), frame.depth(), frame.motion(),
                        frame.guides(), frame.picture(), JITTER_SIGN * frame.jitter().x(),
                        JITTER_SIGN * frame.jitter().y(), frame.frameMs(), frame.resets());
            }

            @Override
            public void destroy() {
                DlssUpscaling.this.library.release(feature);
            }
        };
    }
}
