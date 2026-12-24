package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Averages the scene's linear light over the last frames, whose camera rays go through other points of the pixels each
 * time ({@code FrameView.jitter}), see {@code taa_pass.slang}. Writes {@code Target.ANTI_ALIASED}
 * and {@code Target.ANTI_ALIASED_SPEED}.
 */
public final class TemporalAntiAliasingPass implements AutoCloseable {
    private final SunflowerVulkanContext ctx;
    private final ComputePipeline pipeline;

    /** @throws RuntimeException if the shader fails to load */
    public TemporalAntiAliasingPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = new ComputePipeline(ctx, "post/taa_pass", scene.descriptors,
                Binding.IMAGE, Binding.IMAGE, Binding.SAMPLED, Binding.OUTPUT, Binding.IMAGE, Binding.OUTPUT);
    }

    public void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        descriptors.image(0, targets.sceneLight());
        descriptors.image(1, targets.image(Target.PICTURE_MOTION));
        descriptors.image(2, targets.previousImage(Target.ANTI_ALIASED));
        descriptors.image(3, targets.image(Target.ANTI_ALIASED));
        descriptors.image(4, targets.previousImage(Target.ANTI_ALIASED_SPEED));
        descriptors.image(5, targets.image(Target.ANTI_ALIASED_SPEED));

        this.pipeline.dispatch(cb, frame, targets.width(), targets.height());
        this.ctx.profiler.mark(cb, Section.POST, "temporal anti-aliasing");
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
