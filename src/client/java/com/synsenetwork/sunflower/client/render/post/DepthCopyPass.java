package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.GraphicsPipeline;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/**
 * Replaces vanilla's depth buffer with the traced reverse-Z depth so vanilla's overlays (outline, hand) occlude
 * properly. Uses a fullscreen draw because a colour storage image cannot be copied directly to a depth attachment.
 */
public final class DepthCopyPass implements AutoCloseable {
    /** Picture size and centered crop in depth_copy_pass.slang. */
    private static final int PUSH_BYTES = 4 * Integer.BYTES;
    private static final int FULLSCREEN_TRIANGLE_VERTICES = 3;

    private final GraphicsPipeline pipeline;

    public DepthCopyPass(SunflowerVulkanContext ctx) {
        this.pipeline = new GraphicsPipeline(ctx, "post/depth_copy_pass", GraphicsPipeline.Output.DEPTH, PUSH_BYTES,
                DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE));
    }

    /**
     * @param depth reverse-Z depth in an {@code R32_SFLOAT} image, which is stretched to the target if it is smaller
     * @param width of the target
     */
    public void write(VkCommandBuffer cb, SunflowerImage depth, long targetView, int width, int height,
                      int pictureWidth, int pictureHeight) {
        this.pipeline.descriptors.image(0, depth.view, 0);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer crop = stack.malloc(PUSH_BYTES).putInt(pictureWidth).putInt(pictureHeight)
                    .putInt((pictureWidth - width) / 2).putInt((pictureHeight - height) / 2).flip();
            this.pipeline.draw(cb, width, height, VK12.VK_NULL_HANDLE, targetView, crop,
                    FULLSCREEN_TRIANGLE_VERTICES, 1);
        }
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
