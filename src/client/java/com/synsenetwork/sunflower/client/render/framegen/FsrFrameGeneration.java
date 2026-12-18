package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.client.fsr.FsrFrameGenerationLibrary;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.lang.foreign.MemorySegment;

/**
 * AMD's FSR frame generation, whose network runs on devices that were created with {@code RayTracingFeatures.FSR_4}
 * and {@code FSR_4_FRAME_GENERATION}. An experiment: see {@code FsrFrameGenerationLibrary} for what answers its calls.
 */
final class FsrFrameGeneration implements FrameGeneration {
    private final SunflowerVulkanContext ctx;
    private final FsrFrameGenerationLibrary library;

    private FsrFrameGeneration(SunflowerVulkanContext ctx, FsrFrameGenerationLibrary library) {
        this.ctx = ctx;
        this.library = library;
    }

    /** @throws IllegalStateException if the device or the library is missing something */
    static FsrFrameGeneration load(SunflowerVulkanContext ctx) {
        var capabilities = ctx.vkDevice().getCapabilities();
        if (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8
                || !capabilities.VK_EXT_shader_image_atomic_int64) {
            throw new IllegalStateException("the device lacks what its network needs");
        }
        return new FsrFrameGeneration(ctx, FsrFrameGenerationLibrary.load());
    }

    @Override
    public Context createContext(int pictureWidth, int pictureHeight, SunflowerImage worldPicture) {
        // The depth and motion that FSR gets are as large as the picture.
        MemorySegment context = this.library.createContext(
                this.ctx.vkDevice(), pictureWidth, pictureHeight, pictureWidth, pictureHeight);
        try {
            this.library.configure(context, worldPicture);
        } catch (IllegalStateException e) {
            this.library.destroyContext(context);
            throw e;
        }

        return new Context() {
            @Override
            public void record(VkCommandBuffer cb, Frame frame) {
                var library = FsrFrameGeneration.this.library;
                var camera = FsrFrameGeneration.this.camera(frame.view(), frame.anchor());
                library.prepare(context, cb, frame.number(), frame.depth(), frame.motion(), camera, frame.resets());
                library.generate(context, cb, frame.number(), frame.finishedPicture(), frame.between(), frame.resets());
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

        // Vanilla's reverse-Z projection: depth is near * (far - z) / ((far - near) * z).
        Matrix4f viewToClip = view.worldToClip().mul(view.viewToWorld(), new Matrix4f());
        float nearDistance = viewToClip.m32() / (viewToClip.m22() + 1);
        float farDistance = viewToClip.m32() / viewToClip.m22();
        float verticalAngle = 2 * (float) Math.atan(1 / viewToClip.m11());
        return new FsrFrameGenerationLibrary.Camera(position, right, down, view.forward(), nearDistance, farDistance,
                verticalAngle);
    }
}
