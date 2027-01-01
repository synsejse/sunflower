package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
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

import java.nio.LongBuffer;

/**
 * Draws triangles into vanilla's main target or an image of ours, in a render pass of their own. The shader makes up
 * its vertices, with the entry points {@code vertexMain} and {@code fragmentMain}.
 */
public final class GraphicsPipeline implements AutoCloseable {
    public enum Output {
        /** Fills both attachments, including reverse-Z depth for the overlays to come. */
        PICTURE,
        /** Premultiplied RGB and coverage over the target, independent of depth. */
        OVERLAY,
        /** Adds up strips of triangles in a cleared image of one FP16 channel. */
        LIGHT
    }

    private static final int STAGES = VK12.VK_SHADER_STAGE_VERTEX_BIT | VK12.VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int ALL_CHANNELS = VK12.VK_COLOR_COMPONENT_R_BIT | VK12.VK_COLOR_COMPONENT_G_BIT
            | VK12.VK_COLOR_COMPONENT_B_BIT | VK12.VK_COLOR_COMPONENT_A_BIT;

    private final Gpu gpu;
    private final Output output;
    private final long layout;
    private final PushConstants pushConstants;
    private final ShaderPipelines.Pipeline pipeline;
    public final PassDescriptors descriptors;
    private boolean closed;

    /** @param pushConstantBytes 0 for none */
    public GraphicsPipeline(Gpu gpu, String shader, Output output, int pushConstantBytes,
                            Binding... bindings) {
        this.gpu = gpu;
        this.output = output;
        this.descriptors = new PassDescriptors(gpu, STAGES, bindings);
        try {
            this.layout = gpu.createPipelineLayout(shader, STAGES, pushConstantBytes, this.descriptors.layout);
            this.pushConstants = new PushConstants(this.layout, STAGES, pushConstantBytes);
            this.pipeline = gpu.pipelines.register(shader, this.layout, code -> this.create(shader, code), false);
        } catch (RuntimeException e) {
            this.descriptors.close();
            throw e;
        }
    }

    private long create(String shader, ShaderCode code) {
        boolean writesDepth = this.output == Output.PICTURE;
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
                    .depthAttachmentFormat(writesDepth ? VK12.VK_FORMAT_D32_SFLOAT : VK12.VK_FORMAT_UNDEFINED);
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
                    stack.ints(isLight ? PixelFormat.R16F.vulkan : PixelFormat.RGBA8.vulkan));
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
                            // Nothing is written without the test.
                            .depthTestEnable(writesDepth)
                            .depthWriteEnable(writesDepth)
                            .depthCompareOp(VK12.VK_COMPARE_OP_ALWAYS))
                    .pColorBlendState(blending)
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(
                            stack.ints(VK12.VK_DYNAMIC_STATE_VIEWPORT, VK12.VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(this.layout);

            LongBuffer pPipeline = stack.mallocLong(1);
            long start = System.nanoTime();
            this.gpu.check(VK12.vkCreateGraphicsPipelines(
                            this.gpu.vkDevice(), this.gpu.pipelineCache.handle(), info, null, pPipeline),
                    "Failed to create graphics pipeline " + shader);
            this.gpu.pipelineCache.recordCreation(shader, start);
            return pPipeline.get(0);
        }
    }

    /**
     * Fills all of its targets.
     *
     * @param color         {@link PixelFormat#RGBA8}, or {@link PixelFormat#R16F} for {@link Output#LIGHT}
     * @param depth         vanilla's, as large as {@code color}, for {@link Output#PICTURE}, and {@code null} without
     * @param pushConstants {@code null} if the pipeline has none
     */
    public void draw(GpuCommands commands, ImageView color, @Nullable ImageView depth,
                     @Nullable ShaderStruct pushConstants, int vertexCount, int instanceCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRect2D.Buffer area = VkRect2D.calloc(1, stack);
            area.extent().set(color.width(), color.height());

            VkRenderingInfo rendering = VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(area.get(0))
                    .layerCount(1);
            if (depth != null) {
                rendering.pDepthAttachment(VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                        .imageView(depth.handle())
                        .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                        .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                        .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE));
            }
            rendering.pColorAttachments(VkRenderingAttachmentInfo.calloc(1, stack).sType$Default()
                    .imageView(color.handle())
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(switch (this.output) {
                        case PICTURE -> VK12.VK_ATTACHMENT_LOAD_OP_DONT_CARE;
                        case OVERLAY -> VK12.VK_ATTACHMENT_LOAD_OP_LOAD;
                        case LIGHT -> VK12.VK_ATTACHMENT_LOAD_OP_CLEAR;
                    })
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE));

            VK13.vkCmdBeginRendering(commands.buffer, rendering);

            VK12.vkCmdBindPipeline(commands.buffer, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipeline.handle());
            this.descriptors.push(commands, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.layout, 0);
            if (pushConstants != null) {
                this.pushConstants.push(commands, pushConstants);
            }
            VK12.vkCmdSetViewport(commands.buffer, 0,
                    VkViewport.calloc(1, stack).width(color.width()).height(color.height()).maxDepth(1));
            VK12.vkCmdSetScissor(commands.buffer, 0, area);

            VK12.vkCmdDraw(commands.buffer, vertexCount, instanceCount, 0, 0);
            VK13.vkCmdEndRendering(commands.buffer);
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
