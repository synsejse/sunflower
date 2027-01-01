package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.gpu.pipeline.GraphicsPipeline;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import org.lwjgl.vulkan.VK14;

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

    private final Gpu gpu;
    private final FrameUniforms uniforms;
    private final GraphicsPipeline pipeline;
    private final SunflowerImage image;

    public Caustics(Gpu gpu, FrameUniforms uniforms, NoiseTexture waves) {
        this.gpu = gpu;
        this.uniforms = uniforms;
        this.image = new SunflowerImage(gpu, "caustics", PixelFormat.R16F, WIDTH, HEIGHT, ImageUse.DRAW_TARGET);
        this.pipeline = new GraphicsPipeline(gpu, "translucency/caustics_pass", GraphicsPipeline.Output.LIGHT, 0,
                Binding.UNIFORMS, Binding.SAMPLED);
        waves.write(this.pipeline.descriptors, 1);
    }

    public void write(DescriptorSets descriptors, int binding) {
        descriptors.image(binding, this.image.view, this.gpu.linearSampler);
    }

    /** After {@link FrameUniforms} has written the frame. {@code Barriers.sceneToTracing} orders it before its use. */
    public void record(GpuCommands commands) {
        this.pipeline.descriptors.buffer(0, this.uniforms.buffer());
        this.pipeline.draw(commands, WIDTH, HEIGHT, this.image.view, VK14.VK_NULL_HANDLE, null, ROW_VERTICES,
                TILES * ROW_CELLS);
        commands.mark(Section.GEOMETRY, "caustics");
    }

    @Override
    public void close() {
        this.pipeline.close();
        this.image.close();
    }
}
