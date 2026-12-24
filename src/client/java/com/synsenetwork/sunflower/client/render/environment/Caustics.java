package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.GraphicsPipeline;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * The light that waves bundle below the surface of water ({@code caustics_pass.slang}), drawn anew each frame for the
 * piece of water after which the waves repeat. {@code water_glass.slang} looks it up.
 */
public final class Caustics implements AutoCloseable {
    /** {@code CAUSTICS_SIZE} in {@code waves.slang}: a tile of 512 texels and its border for each of 5 depths. */
    private static final int TILES = 5;
    private static final int HEIGHT = 514;
    private static final int WIDTH = TILES * HEIGHT;
    /** {@code ROW_CELLS} in {@code caustics_pass.slang}. */
    private static final int ROW_CELLS = 152;
    /** A strip of triangles over one row. */
    private static final int ROW_VERTICES = 2 * (ROW_CELLS + 1);

    private final SunflowerVulkanContext ctx;
    private final FrameUniforms uniforms;
    private final GraphicsPipeline pipeline;
    private final SunflowerImage image;

    public Caustics(SunflowerVulkanContext ctx, FrameUniforms uniforms, NoiseTexture waves) {
        this.ctx = ctx;
        this.uniforms = uniforms;
        this.image = new SunflowerImage(ctx, "caustics", VK14.VK_FORMAT_R16_SFLOAT, WIDTH, HEIGHT,
                VK14.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK14.VK_IMAGE_USAGE_SAMPLED_BIT);
        try {
            this.pipeline = new GraphicsPipeline(ctx, "translucency/caustics_pass", GraphicsPipeline.Output.LIGHT, 0,
                    Binding.UNIFORMS, Binding.SAMPLED);
        } catch (RuntimeException e) {
            this.image.close();
            throw e;
        }
        waves.write(this.pipeline.descriptors, 1);
    }

    public void write(DescriptorSets descriptors, int frame, int binding) {
        descriptors.image(frame, binding, this.image.view, this.ctx.linearSampler);
    }

    /** After {@link FrameUniforms} has written the frame. {@code Barriers.sceneToTracing} orders it before its use. */
    public void record(VkCommandBuffer cb, int frame) {
        this.pipeline.descriptors.buffer(0, this.uniforms.buffer(frame));
        this.pipeline.draw(cb, WIDTH, HEIGHT, this.image.view, VK14.VK_NULL_HANDLE, null, ROW_VERTICES,
                TILES * ROW_CELLS);
        this.ctx.profiler.mark(cb, Section.GEOMETRY, "caustics");
    }

    @Override
    public void close() {
        this.pipeline.close();
        this.image.close();
    }
}
