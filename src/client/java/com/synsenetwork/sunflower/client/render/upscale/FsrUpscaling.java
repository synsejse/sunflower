package com.synsenetwork.sunflower.client.render.upscale;

import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.fsr.FsrLibrary;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.lang.foreign.MemorySegment;

/**
 * AMD's FSR 4, whose network runs on devices that were created with {@code RayTracingFeatures.FSR_4}. An experiment:
 * see {@code FsrLibrary} for what answers its calls.
 */
final class FsrUpscaling implements Upscaling {
    private final SunflowerVulkanContext ctx;
    private final FsrLibrary library;

    private FsrUpscaling(SunflowerVulkanContext ctx, FsrLibrary library) {
        this.ctx = ctx;
        this.library = library;
    }

    /** @throws IllegalStateException if the device or the library is missing something */
    static FsrUpscaling load(SunflowerVulkanContext ctx) {
        var capabilities = ctx.vkDevice().getCapabilities();
        if (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8) {
            throw new IllegalStateException("the device lacks what its network needs");
        }
        return new FsrUpscaling(ctx, FsrLibrary.load());
    }

    @Override
    public Context createContext(UpscalingMode mode, int tracedWidth, int tracedHeight, int pictureWidth,
                                 int pictureHeight) {
        MemorySegment context = this.library.createContext(
                this.ctx.vkDevice(), tracedWidth, tracedHeight, pictureWidth, pictureHeight);
        return new Context() {
            @Override
            public void record(VkCommandBuffer cb, Frame frame) {
                // FSR counts the jitter as what moves the picture, which is the other way from where the rays go.
                FsrUpscaling.this.library.dispatch(context, cb, frame.color(), frame.depth(), frame.motion(),
                        frame.picture(), -frame.jitter().x(), -frame.jitter().y(), frame.resets());
            }

            @Override
            public void destroy() {
                FsrUpscaling.this.library.destroyContext(context);
            }
        };
    }
}
