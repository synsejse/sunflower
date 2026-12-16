package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vk.ComputePipeline;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.VkContext;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Averages the scene's linear light over the last frames, whose camera rays go through other points of the pixels each
 * time ({@link FrameView#jitter}), see {@code taa_pass.slang}. Writes {@code Target.ANTI_ALIASED}.
 */
final class TemporalAntiAliasing implements AutoCloseable {
    private final VkContext ctx;
    private final long sampler;
    private final ComputePipeline pipeline;
    private boolean closed;

    /** @throws RuntimeException if the shader fails to load */
    TemporalAntiAliasing(VkContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = new ComputePipeline(ctx, "post/taa_pass", scene.descriptors,
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
        this.sampler = ctx.createLinearSampler("temporal anti-aliasing");
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        var descriptors = this.pipeline.descriptors;
        descriptors.image(0, targets.color(frame).view, 0);
        descriptors.image(1, targets.image(Target.VIEW_Z).view, 0);
        descriptors.image(2, targets.image(Target.MOTION_VECTORS).view, 0);
        descriptors.image(3, targets.previousImage(Target.ANTI_ALIASED).view, this.sampler);
        descriptors.image(4, targets.image(Target.ANTI_ALIASED).view, 0);

        this.pipeline.dispatch(cb, frame, targets.width(), targets.height());
        this.ctx.profiler.mark(cb, "temporal anti-aliasing");
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pipeline.close();
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
