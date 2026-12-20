package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.GraphicsPipeline;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/**
 * Draws the outline of the targeted block into vanilla's main target in the styles that depend on the pixel, see
 * {@code selection_outline_pass.slang}. Vanilla's own lines have one colour.
 */
public final class SelectionOutlinePass implements AutoCloseable {
    /** Of Complementary Shaders' lines. Vanilla's are at least 2.5 pixels wide. */
    public static final float LINE_WIDTH_PIXELS = 2;

    /** Far more than any block of vanilla's has; what exceeds it isn't drawn. */
    private static final int MAX_EDGES = 512;
    /** {@code Edge} in {@code selection_outline_pass.slang} */
    private static final int EDGE_FLOATS = 8;
    private static final int VERTICES_PER_EDGE = 6;

    /** {@code Outline} in {@code selection_outline_pass.slang} */
    private static final int PUSH_CONSTANT_BYTES = 96;
    private static final int OFFSET_COLOR = 64;
    private static final int OFFSET_SCREEN_SIZE = 80;

    private static final int EDGE_BINDING = 0;
    private static final int SCENE_BINDING = 1;

    /** What a channel of the custom colour stands for at most, as Complementary Shaders' default goes beyond 1. */
    private static final float MAX_CUSTOM_COLOR = 1.75f;
    private static final long RAINBOW_PERIOD_NS = 4_000_000_000L;
    private static final double RAINBOWS_PER_BLOCK = 0.2;

    private final SunflowerVulkanContext ctx;
    private final GraphicsPipeline pipeline;
    private final SunflowerBuffer[] edgeBuffers = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    /** This frame's edges, relative to the camera. */
    private final float[] edges = new float[MAX_EDGES * EDGE_FLOATS];
    private int edgeCount;
    private boolean closed;

    public SelectionOutlinePass(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.pipeline = new GraphicsPipeline(ctx, "post/selection_outline_pass", GraphicsPipeline.Output.COLOR,
                PUSH_CONSTANT_BYTES, DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                DescriptorSets.Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE));
        for (int i = 0; i < this.edgeBuffers.length; i++) {
            this.edgeBuffers[i] = SunflowerBuffer.hostVisible(ctx, "selection outline " + i,
                    (long) this.edges.length * Float.BYTES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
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
     * @param targetColor view of vanilla's {@code RGBA8} colour target, centered in {@code scene}
     * @param targetDepth view of its depth target, which already holds the traced depth
     */
    public void write(VkCommandBuffer cb, int frame, SunflowerImage scene, long targetColor, long targetDepth,
                      int width, int height, Matrix4fc worldToClip, Vec3 camera) {
        if (this.edgeCount == 0) {
            return;
        }

        int edgeCount = this.edgeCount;
        this.edgeCount = 0;
        this.edgeBuffers[frame].mapped().asFloatBuffer().put(this.edges, 0, edgeCount * EDGE_FLOATS);
        this.pipeline.descriptors.buffer(EDGE_BINDING, this.edgeBuffers[frame]);
        this.pipeline.descriptors.image(SCENE_BINDING, scene.view, 0);

        this.ctx.barriers.outputToOverlay(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            this.pipeline.draw(cb, width, height, targetColor, targetDepth,
                    this.pushConstants(stack, width, height, worldToClip, camera), VERTICES_PER_EDGE, edgeCount);
        }
        this.ctx.profiler.mark(cb, Section.POST, "selection outline");
    }

    private ByteBuffer pushConstants(MemoryStack stack, int width, int height, Matrix4fc worldToClip, Vec3 camera) {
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
        out.putFloat(OFFSET_SCREEN_SIZE, width)
                .putFloat(OFFSET_SCREEN_SIZE + 4, height)
                .putFloat(OFFSET_SCREEN_SIZE + 8, LINE_WIDTH_PIXELS)
                .putFloat(OFFSET_SCREEN_SIZE + 12, (float) (rainbowPhase - Math.floor(rainbowPhase)));
        return out;
    }

    /** Its fragment shader samples the world before any edge is drawn. */
    public boolean needsBackdrop() {
        return this.edgeCount != 0;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pipeline.close();
        for (SunflowerBuffer buffer : this.edgeBuffers) {
            buffer.close();
        }
    }
}
