package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import org.lwjgl.vulkan.VkCommandBuffer;

/** Halves the picture's or the hands' bloom, ordering the levels after each other and before the blur. */
public final class BloomDownsample implements AutoCloseable {
    private final SunflowerVulkanContext ctx;
    private final ComputePipeline pipeline;

    public BloomDownsample(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = new ComputePipeline(ctx, "post/bloom/bloom_downsample_pass", scene.descriptors,
                Binding.SAMPLED, Binding.OUTPUT, Binding.OUTPUT);
    }

    /** The caller has written level zero and put a barrier after it. */
    public void record(VkCommandBuffer cb, int frame, SunflowerImage pyramid) {
        for (int level = 1; level < pyramid.levels(); level++) {
            int width = Math.max(pyramid.width >> level, 1);
            int height = Math.max(pyramid.height >> level, 1);
            // An odd dimension needs a neighbour from another group. Bind the same view twice for just one level.
            boolean pair = width % 2 == 0 && height % 2 == 0 && level + 1 < pyramid.levels();
            this.pipeline.descriptors.image(0, pyramid.levelView(level - 1));
            this.pipeline.descriptors.image(1, pyramid.levelView(level));
            this.pipeline.descriptors.image(2, pyramid.levelView(pair ? level + 1 : level));
            this.pipeline.dispatch(cb, frame, width, height);
            this.ctx.barriers.computeToCompute(cb);
            if (pair) {
                level++;
            }
        }
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
