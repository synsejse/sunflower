package com.synsenetwork.sunflower.client.vulkan.pipeline;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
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
 * Draws triangles into vanilla's main target or an image of ours, in a render pass of their own. The shader makes up
 * its vertices, with the entry points {@code vertexMain} and {@code fragmentMain}.
 */
public final class GraphicsPipeline implements AutoCloseable {
    public enum Output {
        /** Fills both attachments, including reverse-Z depth for the overlays to come. */
        PICTURE,
        /** Replaces the colour wherever the depth target holds nothing closer. */
        COLOR,
        /** Premultiplied RGB and coverage over the target, independent of depth. */
        OVERLAY,
        /** Adds up strips of triangles in a cleared image of one FP16 channel. */
        LIGHT;

        private boolean usesDepth() {
            return this == PICTURE || this == COLOR;
        }
    }

    private static final int STAGES = VK12.VK_SHADER_STAGE_VERTEX_BIT | VK12.VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int ALL_CHANNELS = VK12.VK_COLOR_COMPONENT_R_BIT | VK12.VK_COLOR_COMPONENT_G_BIT
            | VK12.VK_COLOR_COMPONENT_B_BIT | VK12.VK_COLOR_COMPONENT_A_BIT;

    private final SunflowerVulkanContext ctx;
    private final Output output;
    private final long layout;
    private final ShaderPipelines.Pipeline pipeline;
    public final PassDescriptors descriptors;
    private boolean closed;

    /** @param pushConstantBytes 0 for none */
    public GraphicsPipeline(SunflowerVulkanContext ctx, String shader, Output output, int pushConstantBytes,
                            DescriptorSets.Binding... bindings) {
        this.ctx = ctx;
        this.output = output;
        this.descriptors = new PassDescriptors(ctx, STAGES, bindings);
        try {
            this.layout = ctx.createPipelineLayout(shader, STAGES, pushConstantBytes, this.descriptors.layout);
            this.pipeline = ctx.pipelines.register(shader, this.layout, code -> this.create(shader, code), false);
        } catch (RuntimeException e) {
            this.descriptors.close();
            throw e;
        }
    }

    private long create(String shader, ShaderCode code) {
        boolean usesDepth = this.output.usesDepth();
        boolean isLight = this.output == Output.LIGHT;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_VERTEX_BIT)
                    .pName(stack.UTF8("vertexMain"));
            stages.get(1).sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .pName(stack.UTF8("fragmentMain"));
            stages.forEach(code::describe);

            VkPipelineRenderingCreateInfo formats = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
                    .depthAttachmentFormat(usesDepth ? VK12.VK_FORMAT_D32_SFLOAT : VK12.VK_FORMAT_UNDEFINED);
            VkPipelineColorBlendStateCreateInfo blending = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType$Default();
            VkPipelineColorBlendAttachmentState.Buffer attachment =
                    VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(ALL_CHANNELS);
            if (this.output == Output.OVERLAY) {
                attachment.blendEnable(true)
                        .srcColorBlendFactor(VK12.VK_BLEND_FACTOR_ONE)
                        .dstColorBlendFactor(VK12.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                        .colorBlendOp(VK12.VK_BLEND_OP_ADD)
                        .srcAlphaBlendFactor(VK12.VK_BLEND_FACTOR_ONE)
                        .dstAlphaBlendFactor(VK12.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                        .alphaBlendOp(VK12.VK_BLEND_OP_ADD);
            }
            if (isLight) {
                attachment.blendEnable(true)
                        .srcColorBlendFactor(VK12.VK_BLEND_FACTOR_ONE)
                        .dstColorBlendFactor(VK12.VK_BLEND_FACTOR_ONE)
                        .colorBlendOp(VK12.VK_BLEND_OP_ADD);
            }
            formats.colorAttachmentCount(1).pColorAttachmentFormats(
                    stack.ints(isLight ? VK12.VK_FORMAT_R16_SFLOAT : VK12.VK_FORMAT_R8G8B8A8_UNORM));
            blending.attachmentCount(1).pAttachments(attachment);

            VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default()
                    .pNext(formats)
                    .pStages(stages)
                    .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
                    .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                            .topology(isLight ? VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP
                                    : VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                    .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                            .viewportCount(1).scissorCount(1))
                    .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                            .polygonMode(VK12.VK_POLYGON_MODE_FILL).cullMode(VK12.VK_CULL_MODE_NONE).lineWidth(1))
                    .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                            .rasterizationSamples(VK12.VK_SAMPLE_COUNT_1_BIT))
                    .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                            .depthTestEnable(usesDepth)
                            .depthWriteEnable(this.output == Output.PICTURE)
                            // Depth is reversed: closer is greater.
                            .depthCompareOp(this.output == Output.COLOR
                                    ? VK12.VK_COMPARE_OP_GREATER_OR_EQUAL : VK12.VK_COMPARE_OP_ALWAYS))
                    .pColorBlendState(blending)
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(
                            stack.ints(VK12.VK_DYNAMIC_STATE_VIEWPORT, VK12.VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(this.layout);

            LongBuffer pPipeline = stack.mallocLong(1);
            long start = System.nanoTime();
            this.ctx.check(VK12.vkCreateGraphicsPipelines(
                            this.ctx.vkDevice(), this.ctx.pipelineCache.handle(), info, null, pPipeline),
                    "Failed to create graphics pipeline " + shader);
            this.ctx.pipelineCache.recordCreation(shader, start);
            return pPipeline.get(0);
        }
    }

    /**
     * Draws into targets of the given size, which are in {@code VK_IMAGE_LAYOUT_GENERAL}.
     *
     * @param colorView     view of an {@code RGBA8} target, or an {@code R16_SFLOAT} one for {@link Output#LIGHT}
     * @param depthView     view of a {@code D32} target for {@link Output#PICTURE} and {@link Output#COLOR}
     * @param pushConstants {@code null} if the pipeline has none
     */
    public void draw(VkCommandBuffer cb, int width, int height, long colorView, long depthView,
                     @Nullable ByteBuffer pushConstants, int vertexCount, int instanceCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRect2D.Buffer area = VkRect2D.calloc(1, stack);
            area.extent().set(width, height);

            VkRenderingInfo rendering = VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(area.get(0))
                    .layerCount(1);
            if (this.output.usesDepth()) {
                rendering.pDepthAttachment(VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                        .imageView(depthView)
                        .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                        .loadOp(this.output == Output.COLOR
                                ? VK12.VK_ATTACHMENT_LOAD_OP_LOAD : VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                        .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE));
            }
            rendering.pColorAttachments(VkRenderingAttachmentInfo.calloc(1, stack).sType$Default()
                    .imageView(colorView)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(switch (this.output) {
                        case PICTURE -> VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE;
                        case COLOR, OVERLAY -> VK12.VK_ATTACHMENT_LOAD_OP_LOAD;
                        case LIGHT -> VK12.VK_ATTACHMENT_LOAD_OP_CLEAR;
                    })
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE));

            VK13.vkCmdBeginRendering(cb, rendering);

            VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipeline.handle());
            this.descriptors.push(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.layout, 0);
            if (pushConstants != null) {
                VK12.vkCmdPushConstants(cb, this.layout, STAGES, 0, pushConstants);
            }
            VK12.vkCmdSetViewport(cb, 0, VkViewport.calloc(1, stack).width(width).height(height).maxDepth(1));
            VK12.vkCmdSetScissor(cb, 0, area);

            VK12.vkCmdDraw(cb, vertexCount, instanceCount, 0, 0);
            VK13.vkCmdEndRendering(cb);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pipeline.close();
        this.descriptors.close();
    }
}
