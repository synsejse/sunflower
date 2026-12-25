package com.synsenetwork.sunflower.client.render.upscale;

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

    /** DLSS wants the size that it names for each mode, and Ray Reconstruction takes no other. */
    @Override
    public Size tracedSize(UpscalingMode mode, int pictureWidth, int pictureHeight) {
        DlssLibrary.Quality quality = this.quality(mode);
        if (quality == DlssLibrary.Quality.DLAA) {
            return new Size(pictureWidth, pictureHeight);
        }

        DlssLibrary.TracedSize size = this.library.tracedSize(quality, pictureWidth, pictureHeight);
        return new Size(size.width(), size.height());
    }

    @Override
    public Context createContext(UpscalingMode mode, Size traced, int pictureWidth, int pictureHeight) {
        // The command buffer has to be ended and submitted even if NGX fails.
        DlssLibrary.Feature[] created = new DlssLibrary.Feature[1];
        IllegalStateException[] failure = new IllegalStateException[1];
        this.ctx.runTransient(cb -> {
            try {
                created[0] = this.library.create(this.ctx.vkDevice(), cb, this.quality(mode), traced.width(),
                        traced.height(), pictureWidth, pictureHeight);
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

    private DlssLibrary.Quality quality(UpscalingMode mode) {
        return switch (mode) {
            case OFF, NATIVE -> DlssLibrary.Quality.DLAA;
            case QUALITY -> DlssLibrary.Quality.QUALITY;
            case BALANCED -> DlssLibrary.Quality.BALANCED;
            case PERFORMANCE -> DlssLibrary.Quality.PERFORMANCE;
            case ULTRA_PERFORMANCE -> DlssLibrary.Quality.ULTRA_PERFORMANCE;
        };
    }
}
