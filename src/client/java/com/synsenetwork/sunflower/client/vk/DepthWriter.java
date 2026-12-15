package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkViewport;

import java.nio.LongBuffer;

/**
 * Replaces vanilla's depth buffer with the traced reverse-Z depth so vanilla's overlays (outline, hand) occlude
 * properly. Uses a fullscreen draw because a colour storage image cannot be copied directly to a depth attachment.
 */
public final class DepthWriter implements AutoCloseable {
    private static final int FULLSCREEN_TRIANGLE_VERTICES = 3;

    private final VkContext ctx;
    private final DescriptorSets descriptors;
    private final long layout;
    private final long pipeline;
    private boolean closed;

    public DepthWriter(VkContext ctx) {
        this.ctx = ctx;
        long module = ctx.createShaderModule("depth_writer");
        this.descriptors = new DescriptorSets(ctx, VK12.VK_SHADER_STAGE_FRAGMENT_BIT,
                DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE));

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pLong = stack.mallocLong(1);
            ctx.check(VK12.vkCreatePipelineLayout(ctx.vkDevice(), VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType$Default().pSetLayouts(stack.longs(this.descriptors.layout)), null, pLong),
                    "Failed to create depth writer layout");
            this.layout = pLong.get(0);

            var stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_VERTEX_BIT)
                    .module(module)
                    .pName(stack.UTF8("vertexMain"));
            stages.get(1).sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(module)
                    .pName(stack.UTF8("fragmentMain"));

            var pipelineInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default()
                    .pNext(VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
                            .depthAttachmentFormat(VK12.VK_FORMAT_D32_SFLOAT))
                    .pStages(stages)
                    .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
                    .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                            .topology(VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                    .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                            .viewportCount(1).scissorCount(1))
                    .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                            .polygonMode(VK12.VK_POLYGON_MODE_FILL).cullMode(VK12.VK_CULL_MODE_NONE).lineWidth(1))
                    .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                            .rasterizationSamples(VK12.VK_SAMPLE_COUNT_1_BIT))
                    .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                            .depthTestEnable(true).depthWriteEnable(true).depthCompareOp(VK12.VK_COMPARE_OP_ALWAYS))
                    .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default())
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(
                            stack.ints(VK12.VK_DYNAMIC_STATE_VIEWPORT, VK12.VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(this.layout);

            ctx.check(VK12.vkCreateGraphicsPipelines(ctx.vkDevice(), VK12.VK_NULL_HANDLE, pipelineInfo, null, pLong),
                    "Failed to create depth writer pipeline");
            this.pipeline = pLong.get(0);
        } finally {
            VK12.vkDestroyShaderModule(ctx.vkDevice(), module, null);
        }
    }

    /** @param depth reverse-Z depth in an {@code R32_SFLOAT} image matching the target dimensions */
    public void write(VkCommandBuffer cb, int frame, VkImageAlloc depth, long targetView) {
        this.descriptors.image(frame, 0, depth.view, 0);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(1, stack);
            area.extent().set(depth.width, depth.height);

            var attachment = VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                    .imageView(targetView)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE);
            KHRDynamicRendering.vkCmdBeginRenderingKHR(cb, VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(area.get(0))
                    .layerCount(1)
                    .pDepthAttachment(attachment));

            VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipeline);
            VK12.vkCmdBindDescriptorSets(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.layout, 0,
                    stack.longs(this.descriptors.set(frame)), null);
            VK12.vkCmdSetViewport(cb, 0, VkViewport.calloc(1, stack)
                    .width(depth.width).height(depth.height).maxDepth(1));
            VK12.vkCmdSetScissor(cb, 0, area);

            VK12.vkCmdDraw(cb, FULLSCREEN_TRIANGLE_VERTICES, 1, 0, 0);
            KHRDynamicRendering.vkCmdEndRenderingKHR(cb);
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
