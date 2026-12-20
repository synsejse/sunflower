package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.client.fsr.FsrFrameGenerationLibrary;
import com.synsenetwork.sunflower.client.fsr.FsrVersion;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.vulkan.VKCapabilitiesDevice;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.lang.foreign.MemorySegment;

/**
 * AMD's FSR frame generation of one generation. That of FSR 4 is a network, which runs on devices that were created
 * with {@code RayTracingFeatures.FSR_4} and {@code FSR_4_FRAME_GENERATION}. See
 * {@code FsrFrameGenerationLibrary} for what answers its calls.
 */
final class FsrFrameGeneration implements FrameGeneration {
    private final FsrFrameGenerationLibrary library;

    private FsrFrameGeneration(FsrFrameGenerationLibrary library) {
        this.library = library;
    }

    /** @throws IllegalStateException if the device or the library is missing something */
    static FsrFrameGeneration load(SunflowerVulkanContext ctx, FsrVersion version) {
        VKCapabilitiesDevice capabilities = ctx.vkDevice().getCapabilities();
        version.checkDevice(capabilities);
        if (version == FsrVersion.FSR_4 && !capabilities.VK_EXT_shader_image_atomic_int64) {
            throw new IllegalStateException("device lacks VK_EXT_shader_image_atomic_int64");
        }
        return new FsrFrameGeneration(FsrFrameGenerationLibrary.load(version, ctx.vkDevice()));
    }

    @Override
    public String version() {
        return this.library.effectVersion();
    }

    @Override
    public Context createContext(int pictureWidth, int pictureHeight, SunflowerImage worldPicture) {
        // The depth and motion that FSR gets are as large as the picture.
        MemorySegment context = this.library.createContext(pictureWidth, pictureHeight, pictureWidth,
                pictureHeight, worldPicture.format);
        try {
            this.library.configure(context, worldPicture);
        } catch (IllegalStateException e) {
            this.library.destroyContext(context);
            throw e;
        }

        return new Context() {
            @Override
            public void record(VkCommandBuffer cb, Frame frame) {
                FsrFrameGenerationLibrary library = FsrFrameGeneration.this.library;
                FsrFrameGenerationLibrary.Camera camera = FsrFrameGeneration.this.camera(frame.view(), frame.anchor());
                library.prepare(context, cb, frame.number(), frame.depth(), frame.motion(), camera,
                        frame.frameSeconds(), frame.resets());
                library.generate(context, cb, frame.number(), frame.finishedPicture(), frame.between(),
                        frame.colorSpace(), frame.peakNits(), frame.resets());
            }

            @Override
            public void destroy() {
                FsrFrameGeneration.this.library.destroyContext(context);
            }
        };
    }

    /**
     * FSR's camera has a plain perspective projection and looks along +z with +y towards row 0 of the images. Ours
     * have row 0 at the bottom of the screen, so its y axis is our down.
     */
    private FsrFrameGenerationLibrary.Camera camera(CameraView view, Vec3 anchor) {
        Matrix4f worldToView = view.worldToView(anchor);
        Vector3f right = worldToView.getRow(0, new Vector3f());
        Vector3f down = worldToView.getRow(1, new Vector3f()).negate();
        Vector3f position = view.camera().subtract(anchor).toVector3f().add(view.eye());

        CameraView.Lens lens = view.lens();
        return new FsrFrameGenerationLibrary.Camera(position, right, down, view.forward(), lens.nearDistance(),
                lens.farDistance(), lens.verticalAngle());
    }
}
