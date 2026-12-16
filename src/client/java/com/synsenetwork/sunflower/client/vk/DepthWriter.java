package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Replaces vanilla's depth buffer with the traced reverse-Z depth so vanilla's overlays (outline, hand) occlude
 * properly. Uses a fullscreen draw because a colour storage image cannot be copied directly to a depth attachment.
 */
public final class DepthWriter implements AutoCloseable {
    private static final int FULLSCREEN_TRIANGLE_VERTICES = 3;

    private final GraphicsPipeline pipeline;

    public DepthWriter(VkContext ctx) {
        this.pipeline = new GraphicsPipeline(ctx, "depth_writer", GraphicsPipeline.Output.DEPTH, 0,
                DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE));
    }

    /** @param depth reverse-Z depth in an {@code R32_SFLOAT} image matching the target dimensions */
    public void write(VkCommandBuffer cb, int frame, VkImageAlloc depth, long targetView) {
        this.pipeline.descriptors.image(frame, 0, depth.view, 0);
        this.pipeline.draw(cb, frame, depth.width, depth.height, VK12.VK_NULL_HANDLE, targetView, null,
                FULLSCREEN_TRIANGLE_VERTICES, 1);
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
