package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/** The exposure that follows the brightness of the picture. It stays on the GPU, which measures and uses it. */
final class EyeAdaptation implements AutoCloseable {
    private static final double NS_PER_SECOND = 1e9;
    /** For a frame that has none before it to go on from. */
    private static final float NO_PREVIOUS_FRAME = -1;

    private final ComputePipeline pipeline;
    private final SunflowerBuffer exposure;
    /** 0 if the last frame did without. */
    private long lastFrameNs;

    EyeAdaptation(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.pipeline = new ComputePipeline(ctx, "post/eye_adaptation_pass", scene.descriptors,
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
        this.exposure = SunflowerBuffer.deviceLocal(
                ctx, "eye adaptation", Float.BYTES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
    }

    /** What {@code post_expose_pass.slang} reads. Holds nothing unless {@link #record} has run this frame. */
    SunflowerBuffer exposure() {
        return this.exposure;
    }

    /** @return the seconds since the last frame that adapted, negative if it has to start over */
    float nextFrame(boolean isOn) {
        if (!isOn) {
            this.lastFrameNs = 0;
            return NO_PREVIOUS_FRAME;
        }

        long now = System.nanoTime();
        float secondsPassed = this.lastFrameNs == 0
                ? NO_PREVIOUS_FRAME
                : (float) ((now - this.lastFrameNs) / NS_PER_SECOND);
        this.lastFrameNs = now;
        return secondsPassed;
    }

    void record(VkCommandBuffer cb, int frame, SunflowerBuffer settings, SunflowerImage scene) {
        this.pipeline.descriptors.buffer(0, settings);
        this.pipeline.descriptors.image(1, scene.view, 0);
        this.pipeline.descriptors.buffer(2, this.exposure);
        this.pipeline.dispatch(cb, frame, 1, 1);
    }

    @Override
    public void close() {
        this.pipeline.close();
        this.exposure.close();
    }
}
