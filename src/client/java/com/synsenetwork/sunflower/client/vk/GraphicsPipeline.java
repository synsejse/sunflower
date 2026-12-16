package com.synsenetwork.sunflower.client.vk;

import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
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

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * Draws triangles into vanilla's main target, in a render pass of their own. The shader makes up its vertices, with the
 * entry points {@code vertexMain} and {@code fragmentMain}, and does any blending itself.
 */
public final class GraphicsPipeline implements AutoCloseable {
    public enum Output {
        /** Replaces all depth that the triangles cover and leaves the colour alone. */
        DEPTH,
        /** Replaces the colour wherever the depth target holds nothing closer. */
        COLOR
    }

    private static final int STAGES = VK12.VK_SHADER_STAGE_VERTEX_BIT | VK12.VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int ALL_CHANNELS = VK12.VK_COLOR_COMPONENT_R_BIT | VK12.VK_COLOR_COMPONENT_G_BIT
            | VK12.VK_COLOR_COMPONENT_B_BIT | VK12.VK_COLOR_COMPONENT_A_BIT;

    private final VkContext ctx;
    private final Output output;
    private final long layout;
    private final long pipeline;
    public final DescriptorSets descriptors;
    private boolean closed;

    /** @param pushConstantBytes 0 for none */
    public GraphicsPipeline(VkContext ctx, String shader, Output output, int pushConstantBytes,
                            DescriptorSets.Binding... bindings) {
        this.ctx = ctx;
        this.output = output;
        // Load shader first so a failed load leaks no descriptors.
        long module = ctx.createShaderModule(shader);
        this.descriptors = new DescriptorSets(ctx, STAGES, bindings);

        try {
            this.layout = ctx.createPipelineLayout(shader, STAGES, pushConstantBytes, this.descriptors.layout);
            this.pipeline = this.create(shader, module);
        } finally {
            VK12.vkDestroyShaderModule(ctx.vkDevice(), module, null);
        }
    }

    private long create(String shader, long module) {
        boolean writesColor = this.output == Output.COLOR;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_VERTEX_BIT)
                    .module(module)
                    .pName(stack.UTF8("vertexMain"));
            stages.get(1).sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(module)
                    .pName(stack.UTF8("fragmentMain"));

            var formats = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
                    .depthAttachmentFormat(VK12.VK_FORMAT_D32_SFLOAT);
            var blending = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
            if (writesColor) {
                formats.colorAttachmentCount(1).pColorAttachmentFormats(stack.ints(VK12.VK_FORMAT_R8G8B8A8_UNORM));
                blending.attachmentCount(1).pAttachments(
                        VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(ALL_CHANNELS));
            }

            var info = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default()
                    .pNext(formats)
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
                            .depthTestEnable(true)
                            .depthWriteEnable(!writesColor)
                            // Depth is reversed: closer is greater.
                            .depthCompareOp(writesColor
                                    ? VK12.VK_COMPARE_OP_GREATER_OR_EQUAL : VK12.VK_COMPARE_OP_ALWAYS))
                    .pColorBlendState(blending)
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(
                            stack.ints(VK12.VK_DYNAMIC_STATE_VIEWPORT, VK12.VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(this.layout);

            LongBuffer pPipeline = stack.mallocLong(1);
            this.ctx.check(VK12.vkCreateGraphicsPipelines(
                            this.ctx.vkDevice(), VK12.VK_NULL_HANDLE, info, null, pPipeline),
                    "Failed to create graphics pipeline " + shader);
            return pPipeline.get(0);
        }
    }

    /**
     * Draws into targets of the given size, which are in {@code VK_IMAGE_LAYOUT_GENERAL}.
     *
     * @param colorView     view of an {@code RGBA8} target, unused unless the output is {@link Output#COLOR}
     * @param depthView     view of a {@code D32} target
     * @param pushConstants {@code null} if the pipeline has none
     */
    public void draw(VkCommandBuffer cb, int frame, int width, int height, long colorView, long depthView,
                     @Nullable ByteBuffer pushConstants, int vertexCount, int instanceCount) {
        boolean writesColor = this.output == Output.COLOR;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(1, stack);
            area.extent().set(width, height);

            var depth = VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                    .imageView(depthView)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(writesColor ? VK12.VK_ATTACHMENT_LOAD_OP_LOAD : VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE);
            var rendering = VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(area.get(0))
                    .layerCount(1)
                    .pDepthAttachment(depth);
            if (writesColor) {
                rendering.pColorAttachments(VkRenderingAttachmentInfo.calloc(1, stack).sType$Default()
                        .imageView(colorView)
                        .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                        .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_LOAD)
                        .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE));
            }
            KHRDynamicRendering.vkCmdBeginRenderingKHR(cb, rendering);

            VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipeline);
            VK12.vkCmdBindDescriptorSets(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.layout, 0,
                    stack.longs(this.descriptors.set(frame)), null);
            if (pushConstants != null) {
                VK12.vkCmdPushConstants(cb, this.layout, STAGES, 0, pushConstants);
            }
            VK12.vkCmdSetViewport(cb, 0, VkViewport.calloc(1, stack).width(width).height(height).maxDepth(1));
            VK12.vkCmdSetScissor(cb, 0, area);

            VK12.vkCmdDraw(cb, vertexCount, instanceCount, 0, 0);
            KHRDynamicRendering.vkCmdEndRenderingKHR(cb);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.ctx.queuePipelineForDestroy(this.pipeline, this.layout);
        this.descriptors.close();
    }
}
