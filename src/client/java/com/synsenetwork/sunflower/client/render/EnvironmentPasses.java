package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.Binding;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.render.environment.Environment;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.render.frame.FrameView;

/**
 * Draws what the other passes look up about sky and water, each of it once per frame and for all pixels: the colors of
 * the sky, the beams of the End, the light below waves, and the waves that swimmers make.
 */
final class EnvironmentPasses implements AutoCloseable {
    private final SceneBindings bindings;
    private final FrameUniforms uniforms;
    private final Environment environment;
    private final ComputePipeline skyPalette;
    private final ComputePipeline endBeams;
    /** The two that {@link Wakes} needs. */
    private final ComputePipeline wakeStep;
    private final ComputePipeline wakeSlope;

    EnvironmentPasses(Gpu gpu, SceneBindings bindings, FrameUniforms uniforms, Environment environment) {
        this.bindings = bindings;
        this.uniforms = uniforms;
        this.environment = environment;
        this.skyPalette = new ComputePipeline(gpu, "sky/sky_palette_pass", bindings.descriptors, Binding.BUFFER);
        this.endBeams = new ComputePipeline(gpu, "air/end_beams_pass", bindings.descriptors, Binding.OUTPUT);
        this.wakeStep = ComputePipeline.withPushConstants(gpu, Wakes.STEP_SHADER, bindings.descriptors,
                Wakes.STEP_CONSTANT_BYTES, Binding.UNIFORMS, Binding.IMAGE, Binding.OUTPUT);
        this.wakeSlope = new ComputePipeline(gpu, Wakes.SLOPE_SHADER, bindings.descriptors,
                Binding.UNIFORMS, Binding.IMAGE, Binding.OUTPUT);
    }

    /** After {@link SceneBindings#write}. Leaves everything that rays need in order for them. */
    void record(GpuCommands commands, FrameView view) {
        this.skyPalette.descriptors.buffer(0, this.bindings.skyPalette);
        this.skyPalette.dispatch(commands, 1, 1);
        if (view.endBeams()) {
            SunflowerImage beams = this.bindings.endBeams;
            this.endBeams.descriptors.image(0, beams);
            this.endBeams.dispatch(commands, beams.width, beams.height);
            commands.mark(Section.LIGHTING, "end_beams");
        }
        if (view.waterCaustics()) {
            this.environment.caustics.record(commands, this.uniforms.buffer());
        }
        this.environment.wakes.record(commands, this.wakeStep, this.wakeSlope);
        commands.barriers.sceneToTracing();
        commands.mark(Section.LIGHTING, "caustics and wakes");
    }

    @Override
    public void close() {
        this.skyPalette.close();
        this.endBeams.close();
        this.wakeStep.close();
        this.wakeSlope.close();
    }
}
