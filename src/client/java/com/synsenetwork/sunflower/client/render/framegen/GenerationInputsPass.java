package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * What {@link FrameGenerator} hands to FSR about the picture that the display shows: its depth, and where everything
 * in it was in the picture before. The traced images don't do, as the frame warp may have turned the picture since.
 * See {@code generation_world_pass.slang}.
 *
 * <p>Takes no memory until {@link #resize}.
 */
public final class GenerationInputsPass implements AutoCloseable {
    /** {@code Shown} in {@code generation_world_pass.slang}. */
    private static final int SETTINGS_BYTES = 208;

    private final SunflowerVulkanContext ctx;
    private final FrameBuffers settings;
    private final ComputePipeline pipeline;
    /** Both are empty while no frames are generated. */
    private final ImageSlot depth;
    private final ImageSlot motion;
    private boolean closed;

    /** @throws RuntimeException if the shader fails to load, with nothing left behind */
    public GenerationInputsPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        // Only with frame generation, which most play without.
        this.pipeline = ComputePipeline.onFirstUse(ctx, "post/generation_world_pass", scene.descriptors,
                Binding.UNIFORMS, Binding.IMAGE, Binding.IMAGE, Binding.OUTPUT, Binding.OUTPUT);
        this.settings = new FrameBuffers(
                ctx, "generation inputs settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        this.depth = new ImageSlot(ctx, "shown depth", VK12.VK_FORMAT_R32_SFLOAT);
        this.motion = new ImageSlot(ctx, "shown motion vectors", VK12.VK_FORMAT_R16G16_SFLOAT);
    }

    /** To the size of the display. Outside of the frame's command buffers, as new images need commands of their own. */
    public void resize(int width, int height) {
        this.depth.fit(width, height);
        this.motion.fit(width, height);
    }

    /** The native, unwarped picture already has depth and motion at display coordinates. */
    public boolean isNeeded() {
        return !this.depth.isEmpty();
    }

    /** Reverse-Z depth of the shown picture. Only after {@link #resize}. */
    public SunflowerImage depth() {
        return this.depth.get();
    }

    /**
     * Where each pixel of the shown picture was in the one before, minus where it is, in UV. Only after
     * {@link #resize}.
     */
    public SunflowerImage motion() {
        return this.motion.get();
    }

    /**
     * Writes {@link #depth} and {@link #motion}. Only after {@link #resize}. The caller has to order what it does with
     * the two after this.
     *
     * @param traced         this frame's picture with the view it was traced from
     * @param tracedMotion   {@code Target.PICTURE_MOTION}
     * @param shown          what the display gets to see of it, from the same eye
     * @param previousTraced where the frame before was traced from, or {@code null} if that showed something else
     * @param previousShown  what the display got to see of it
     */
    public void record(VkCommandBuffer cb, int frame, TracedPicture traced, SunflowerImage tracedMotion,
                       CameraView shown, @Nullable CameraView previousTraced, @Nullable CameraView previousShown) {
        // In doubles, as in FrameWarpPass, whose pictures these have to fit.
        Matrix4d shownToTraced = new Matrix4d(traced.view().worldToClip())
                .mul(new Matrix4d(shown.worldToClip()).invert());
        Matrix4d previousTracedToShown = new Matrix4d();
        if (previousTraced != null && previousShown != null) {
            previousTracedToShown.set(previousShown.worldToClip())
                    .mul(new Matrix4d(previousTraced.worldToClip()).invert());
        }

        SunflowerImage depth = this.depth.get();
        new Std140Writer(this.settings.get(frame).mapped())
                .put(new Matrix4f(shownToTraced))
                .put(new Matrix4f(shownToTraced.invert()))
                .put(new Matrix4f(previousTracedToShown))
                .put(depth.width, depth.height);

        PassDescriptors descriptors = this.pipeline.descriptors;
        descriptors.buffer(0, this.settings.get(frame));
        descriptors.image(1, traced.depth());
        descriptors.image(2, tracedMotion);
        descriptors.image(3, depth);
        descriptors.image(4, this.motion.get());
        this.pipeline.dispatch(cb, frame, depth.width, depth.height);
        this.ctx.profiler.mark(cb, Section.GENERATION, "generation inputs");
    }

    public long imageBytes() {
        return this.depth.sizeBytes() + this.motion.sizeBytes();
    }

    /** Frees the images, as when no frames are generated. */
    public void release() {
        this.depth.release();
        this.motion.release();
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
        this.pipeline.close();
        this.settings.close();
    }
}
