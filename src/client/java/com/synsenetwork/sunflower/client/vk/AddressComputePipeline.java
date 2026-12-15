package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * A compute shader without descriptors. It finds its buffers through the device addresses in its push constants, which
 * suits many small dispatches. The shader entry point is {@code main}.
 */
public final class AddressComputePipeline implements AutoCloseable {
    private final VkContext ctx;
    private final long layout;
    private final long pipeline;
    private boolean closed;

    /** @param pushConstantBytes at most 128, which is all that Vulkan guarantees */
    public AddressComputePipeline(VkContext ctx, String shader, int pushConstantBytes) {
        this.ctx = ctx;
        long module = ctx.createShaderModule(shader);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var range = VkPushConstantRange.calloc(1, stack)
                    .stageFlags(VK12.VK_SHADER_STAGE_COMPUTE_BIT)
                    .size(pushConstantBytes);
            var layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pPushConstantRanges(range);

            LongBuffer pLong = stack.mallocLong(1);
            ctx.check(VK12.vkCreatePipelineLayout(ctx.vkDevice(), layoutInfo, null, pLong),
                    "Failed to create pipeline layout of " + shader);
            this.layout = pLong.get(0);

            var pipelineInfo = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default().layout(this.layout);
            pipelineInfo.stage().sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(module)
                    .pName(stack.UTF8("main"));
            ctx.check(VK12.vkCreateComputePipelines(ctx.vkDevice(), VK12.VK_NULL_HANDLE, pipelineInfo, null, pLong),
                    "Failed to create compute pipeline " + shader);
            this.pipeline = pLong.get(0);
        } finally {
            VK12.vkDestroyShaderModule(ctx.vkDevice(), module, null);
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
        this.ctx.queueForDestroy(() -> {
            VK12.vkDestroyPipeline(this.ctx.vkDevice(), this.pipeline, null);
            VK12.vkDestroyPipelineLayout(this.ctx.vkDevice(), this.layout, null);
        });
    }
}
