package com.synsenetwork.sunflower.client.vulkan.pipeline;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/**
 * A compute shader without descriptors. It finds its buffers through the device addresses in its push constants, which
 * suits many small dispatches. The shader entry point is {@code main}.
 */
public final class AddressComputePipeline implements AutoCloseable {
    private final SunflowerVulkanContext ctx;
    private final long layout;
    private final long pipeline;
    private boolean closed;

    /** @param pushConstantBytes at most 128, which is all that Vulkan guarantees */
    public AddressComputePipeline(SunflowerVulkanContext ctx, String shader, int pushConstantBytes) {
        this.ctx = ctx;
        try (ShaderCode code = ctx.loadShader(shader)) {
            this.layout = ctx.createPipelineLayout(shader, VK12.VK_SHADER_STAGE_COMPUTE_BIT, pushConstantBytes);
            this.pipeline = ctx.createComputePipeline(shader, code, this.layout);
        }
    }

    public void bind(VkCommandBuffer cb) {
        VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
    }

    /** Dispatches workgroups in one dimension. The pipeline must be bound. */
    public void dispatch(VkCommandBuffer cb, ByteBuffer pushConstants, int groupCount) {
        VK12.vkCmdPushConstants(cb, this.layout, VK12.VK_SHADER_STAGE_COMPUTE_BIT, 0, pushConstants);
        VK12.vkCmdDispatch(cb, groupCount, 1, 1);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.ctx.queuePipelineForDestroy(this.pipeline, this.layout);
    }
}
