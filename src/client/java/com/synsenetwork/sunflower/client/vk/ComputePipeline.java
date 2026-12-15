package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;

import java.nio.LongBuffer;

/**
 * A compute shader with two descriptor sets per frame in flight: set 0 is shared between pipelines, set 1 is its own.
 * The shader entry point is {@code main}.
 */
public final class ComputePipeline implements AutoCloseable {
    private static final int WORKGROUP_SIZE = 8;

    private final VkContext ctx;
    private final DescriptorSets shared;
    private final DescriptorSets.Binding[] bindings;
    private final long layout;
    private final long pipeline;
    public final DescriptorSets descriptors;
    private boolean closed;

    /** @param shared set 0, which has to outlive this pipeline */
    public ComputePipeline(VkContext ctx, String shader, DescriptorSets shared, DescriptorSets.Binding... bindings) {
        this.ctx = ctx;
        this.shared = shared;
        this.bindings = bindings;
        // Load shader first so a failed load leaks no descriptors.
        long module = ctx.createShaderModule(shader);
        this.descriptors = new DescriptorSets(ctx, VK12.VK_SHADER_STAGE_COMPUTE_BIT, bindings);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(shared.layout, this.descriptors.layout));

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

    /**
     * More sets like {@link #descriptors}, for a shader that runs several times a frame on different images. The caller
     * closes them.
     */
    public DescriptorSets createDescriptors() {
        return new DescriptorSets(this.ctx, VK12.VK_SHADER_STAGE_COMPUTE_BIT, this.bindings);
    }

    /** Dispatches enough 8x8 workgroups to cover the given image dimensions. */
    public void dispatch(VkCommandBuffer cb, int frame, int width, int height) {
        this.dispatch(cb, frame, this.descriptors, width, height);
    }

    /** The same with sets from {@link #createDescriptors}. */
    public void dispatch(VkCommandBuffer cb, int frame, DescriptorSets own, int width, int height) {
        int groupsX = (width + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE;
        int groupsY = (height + WORKGROUP_SIZE - 1) / WORKGROUP_SIZE;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
            VK12.vkCmdBindDescriptorSets(cb, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, this.layout, 0,
                    stack.longs(this.shared.set(frame), own.set(frame)), null);
            VK12.vkCmdDispatch(cb, groupsX, groupsY, 1);
        }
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
        this.descriptors.close();
    }
}
