package com.synsenetwork.sunflower.client.render.upscale;

import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.fsr.FsrLibrary;
import com.synsenetwork.sunflower.client.fsr.FsrVersion;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.lang.foreign.MemorySegment;

/**
 * AMD's FSR of one generation. FSR 4 is a network, which runs on devices that were created with
 * {@code RayTracingFeatures.FSR_4}. An experiment: see {@code FsrLibrary} for what answers its calls.
 */
final class FsrUpscaling implements Upscaling {
    private final FsrLibrary library;

    private FsrUpscaling(FsrLibrary library) {
        this.library = library;
    }

    /** @throws IllegalStateException if the device or the library is missing something */
    static FsrUpscaling load(SunflowerVulkanContext ctx, FsrVersion version) {
        var capabilities = ctx.vkDevice().getCapabilities();
        if (version == FsrVersion.FSR_4
                && (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8)) {
            throw new IllegalStateException("device lacks VK_KHR_cooperative_matrix or VK_EXT_shader_float8");
        }
        return new FsrUpscaling(FsrLibrary.load(version, ctx.vkDevice()));
    }

    @Override
    public String version() {
        return this.library.effectVersion();
    }

    @Override
    public Context createContext(UpscalingMode mode, int tracedWidth, int tracedHeight, int pictureWidth,
                                 int pictureHeight) {
        MemorySegment context = this.library.createContext(tracedWidth, tracedHeight, pictureWidth, pictureHeight);
        return new Context() {
            @Override
            public void record(VkCommandBuffer cb, Frame frame) {
                CameraView.Lens lens = frame.view().lens();
                // FSR counts the jitter as what moves the picture, which is the other way from where the rays go.
                FsrUpscaling.this.library.dispatch(context, cb, new FsrLibrary.Frame(frame.color(), frame.depth(),
                        frame.motion(), frame.picture(), -frame.jitter().x(), -frame.jitter().y(),
                        lens.nearDistance(), lens.farDistance(), lens.verticalAngle(), frame.frameSeconds(),
                        frame.resets()));
            }

            @Override
            public void destroy() {
                FsrUpscaling.this.library.destroyContext(context);
            }
        };
    }
}
