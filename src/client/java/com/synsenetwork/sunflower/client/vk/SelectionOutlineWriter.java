package com.synsenetwork.sunflower.client.vk;

import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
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
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkViewport;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * Draws the outline of the targeted block into vanilla's main target in the styles that depend on the pixel, see
 * {@code selection_outline.slang}. Vanilla's own lines have one colour.
 */
public final class SelectionOutlineWriter implements AutoCloseable {
    /** Of Complementary Shaders' lines. Vanilla's are at least 2.5 pixels wide. */
    public static final float LINE_WIDTH_PIXELS = 2;

    /** Far more than any block of vanilla's has; what exceeds it isn't drawn. */
    private static final int MAX_EDGES = 512;
    /** {@code Edge} in {@code selection_outline.slang} */
    private static final int EDGE_FLOATS = 8;
    private static final int VERTICES_PER_EDGE = 6;

    /** {@code Outline} in {@code selection_outline.slang} */
    private static final int PUSH_CONSTANT_BYTES = 96;
    private static final int OFFSET_COLOR = 64;
    private static final int OFFSET_SCREEN_SIZE = 80;

    private static final int STAGES = VK12.VK_SHADER_STAGE_VERTEX_BIT | VK12.VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int EDGE_BINDING = 0;
    private static final int SCENE_BINDING = 1;

    /** What a channel of the custom colour stands for at most, as Complementary Shaders' default goes beyond 1. */
    private static final float MAX_CUSTOM_COLOR = 1.75f;
    private static final long RAINBOW_PERIOD_NS = 4_000_000_000L;
    private static final double RAINBOWS_PER_BLOCK = 0.2;

    private final VkContext ctx;
    private final DescriptorSets descriptors;
    private final VkBufferAlloc[] edgeBuffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    private final long layout;
    private final long pipeline;
    /** This frame's edges, relative to the camera. */
    private final float[] edges = new float[MAX_EDGES * EDGE_FLOATS];
    private int edgeCount;
    private boolean closed;

    public SelectionOutlineWriter(VkContext ctx) {
        this.ctx = ctx;
        long module = ctx.createShaderModule("selection_outline");
        this.descriptors = new DescriptorSets(ctx, STAGES,
                DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE));
        for (int i = 0; i < this.edgeBuffers.length; i++) {
            this.edgeBuffers[i] = VkBufferAlloc.hostVisible(ctx, "selection outline " + i,
                    (long) this.edges.length * Float.BYTES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pLong = stack.mallocLong(1);
            ctx.check(VK12.vkCreatePipelineLayout(ctx.vkDevice(), VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType$Default()
                            .pSetLayouts(stack.longs(this.descriptors.layout))
                            .pPushConstantRanges(VkPushConstantRange.calloc(1, stack)
                                    .stageFlags(STAGES).size(PUSH_CONSTANT_BYTES)), null, pLong),
                    "Failed to create selection outline layout");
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

            // The shader blends, since what it does with the pixel below is beyond fixed blending.
            var colorBlend = VkPipelineColorBlendAttachmentState.calloc(1, stack)
                    .colorWriteMask(VK12.VK_COLOR_COMPONENT_R_BIT | VK12.VK_COLOR_COMPONENT_G_BIT
                            | VK12.VK_COLOR_COMPONENT_B_BIT | VK12.VK_COLOR_COMPONENT_A_BIT);
            var pipelineInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default()
                    .pNext(VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
                            .colorAttachmentCount(1)
                            .pColorAttachmentFormats(stack.ints(VK12.VK_FORMAT_R8G8B8A8_UNORM))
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
                            .depthTestEnable(true).depthCompareOp(VK12.VK_COMPARE_OP_GREATER_OR_EQUAL))
                    .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
                            .attachmentCount(1).pAttachments(colorBlend))
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default().pDynamicStates(
                            stack.ints(VK12.VK_DYNAMIC_STATE_VIEWPORT, VK12.VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(this.layout);

            ctx.check(VK12.vkCreateGraphicsPipelines(ctx.vkDevice(), VK12.VK_NULL_HANDLE, pipelineInfo, null, pLong),
                    "Failed to create selection outline pipeline");
            this.pipeline = pLong.get(0);
        } finally {
            VK12.vkDestroyShaderModule(ctx.vkDevice(), module, null);
        }
    }

    /** Keeps the outline for this frame's {@link #write}, as vanilla submits it before any GPU work. */
    public void capture(BlockOutlineRenderState outline, Vec3 camera) {
        Vec3 corner = Vec3.atLowerCornerOf(outline.pos()).subtract(camera);
        this.edgeCount = 0;
        outline.shape().forAllEdges((x1, y1, z1, x2, y2, z2) -> {
            if (this.edgeCount == MAX_EDGES) {
                return;
            }

            int offset = this.edgeCount++ * EDGE_FLOATS;
            this.edges[offset] = (float) (corner.x + x1);
            this.edges[offset + 1] = (float) (corner.y + y1);
            this.edges[offset + 2] = (float) (corner.z + z1);
            this.edges[offset + 4] = (float) (corner.x + x2);
            this.edges[offset + 5] = (float) (corner.y + y2);
            this.edges[offset + 6] = (float) (corner.z + z2);
        });
    }

    /**
     * Draws what was captured for this frame, if anything.
     *
     * @param scene       what the colour target already shows
     * @param targetColor view of vanilla's {@code RGBA8} colour target, as large as {@code scene}
     * @param targetDepth view of its depth target, which already holds the traced depth
     */
    public void write(VkCommandBuffer cb, int frame, VkImageAlloc scene, long targetColor, long targetDepth,
                      Matrix4fc worldToClip, Vec3 camera) {
        if (this.edgeCount == 0) {
            return;
        }

        int edgeCount = this.edgeCount;
        this.edgeCount = 0;
        this.edgeBuffers[frame].mapped().asFloatBuffer().put(this.edges, 0, edgeCount * EDGE_FLOATS);
        this.descriptors.buffer(frame, EDGE_BINDING, this.edgeBuffers[frame]);
        this.descriptors.image(frame, SCENE_BINDING, scene.view, 0);

        // After the copy into the colour target and the draw that filled the depth target.
        this.ctx.memoryBarrier(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var area = VkRect2D.calloc(1, stack);
            area.extent().set(scene.width, scene.height);

            var colorAttachment = VkRenderingAttachmentInfo.calloc(1, stack).sType$Default()
                    .imageView(targetColor)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE);
            var depthAttachment = VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                    .imageView(targetDepth)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(VK12.VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK12.VK_ATTACHMENT_STORE_OP_STORE);
            KHRDynamicRendering.vkCmdBeginRenderingKHR(cb, VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(area.get(0))
                    .layerCount(1)
                    .pColorAttachments(colorAttachment)
                    .pDepthAttachment(depthAttachment));

            VK12.vkCmdBindPipeline(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.pipeline);
            VK12.vkCmdBindDescriptorSets(cb, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, this.layout, 0,
                    stack.longs(this.descriptors.set(frame)), null);
            VK12.vkCmdPushConstants(cb, this.layout, STAGES, 0,
                    this.pushConstants(stack, scene, worldToClip, camera));
            VK12.vkCmdSetViewport(cb, 0, VkViewport.calloc(1, stack)
                    .width(scene.width).height(scene.height).maxDepth(1));
            VK12.vkCmdSetScissor(cb, 0, area);

            VK12.vkCmdDraw(cb, VERTICES_PER_EDGE, edgeCount, 0, 0);
            KHRDynamicRendering.vkCmdEndRenderingKHR(cb);
        }
        this.ctx.profiler.mark(cb, "selection outline");
    }

    private ByteBuffer pushConstants(MemoryStack stack, VkImageAlloc scene, Matrix4fc worldToClip, Vec3 camera) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        float red = config.selectionOutlineBrightness;
        float green = red;
        float blue = red;
        if (config.selectionOutline == SelectionOutlineStyle.CUSTOM_COLOR) {
            float scale = MAX_CUSTOM_COLOR / 255;
            red *= config.selectionOutlineColor.getRed() * scale;
            green *= config.selectionOutlineColor.getGreen() * scale;
            blue *= config.selectionOutlineColor.getBlue() * scale;
        }

        // In doubles, since a float would lose the fraction far from the world's origin.
        double rainbowPhase = (double) (System.nanoTime() % RAINBOW_PERIOD_NS) / RAINBOW_PERIOD_NS
                + (camera.x + camera.y + camera.z) * RAINBOWS_PER_BLOCK;

        ByteBuffer out = stack.calloc(PUSH_CONSTANT_BYTES);
        worldToClip.get(0, out);
        out.putFloat(OFFSET_COLOR, red)
                .putFloat(OFFSET_COLOR + 4, green)
                .putFloat(OFFSET_COLOR + 8, blue)
                .putInt(OFFSET_COLOR + 12, config.selectionOutline.ordinal());
        out.putFloat(OFFSET_SCREEN_SIZE, scene.width)
                .putFloat(OFFSET_SCREEN_SIZE + 4, scene.height)
                .putFloat(OFFSET_SCREEN_SIZE + 8, LINE_WIDTH_PIXELS)
                .putFloat(OFFSET_SCREEN_SIZE + 12, (float) (rainbowPhase - Math.floor(rainbowPhase)));
        return out;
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
        for (VkBufferAlloc buffer : this.edgeBuffers) {
            buffer.close();
        }
    }
}
