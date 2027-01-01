package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
import com.synsenetwork.sunflower.client.render.environment.WeatherPass;
import com.synsenetwork.sunflower.client.render.framegen.GenerationInputsPass;
import com.synsenetwork.sunflower.client.render.hand.HandLayerPass;
import com.synsenetwork.sunflower.client.render.post.PostProcessPass;
import com.synsenetwork.sunflower.client.render.post.TemporalAntiAliasingPass;
import com.synsenetwork.sunflower.client.render.warp.FrameWarpPass;

import java.util.EnumMap;
import java.util.Map;

/** Passes keep their descriptors and images across shader reloads. */
final class RenderPasses implements AutoCloseable {
    final ComputePipeline skyPalette;
    final ComputePipeline endBeams;
    /** The two that {@link Wakes} needs. */
    final ComputePipeline wakeStep;
    final ComputePipeline wakeSlope;
    final Map<Shader, ScreenPass> screen = new EnumMap<>(Shader.class);
    final CompositePass composite;
    final TemporalAntiAliasingPass temporalAntiAliasing;
    final WeatherPass weather;
    final PostProcessPass post;
    final HandLayerPass hands;
    final FrameWarpPass warp;
    final GenerationInputsPass generationInputs;

    RenderPasses(Gpu gpu, SceneBindings scene) {
        this.skyPalette = new ComputePipeline(gpu, "sky/sky_palette_pass", scene.descriptors, Binding.BUFFER);
        this.endBeams = new ComputePipeline(gpu, "air/end_beams_pass", scene.descriptors, Binding.OUTPUT);
        this.wakeStep = ComputePipeline.withPushConstants(gpu, Wakes.STEP_SHADER, scene.descriptors,
                Wakes.STEP_CONSTANT_BYTES, Binding.UNIFORMS, Binding.IMAGE, Binding.OUTPUT);
        this.wakeSlope = new ComputePipeline(gpu, Wakes.SLOPE_SHADER, scene.descriptors,
                Binding.UNIFORMS, Binding.IMAGE, Binding.OUTPUT);
        for (Shader shader : Shader.values()) {
            this.screen.put(shader, new ScreenPass(gpu, scene, shader));
        }
        this.composite = new CompositePass(gpu, scene);
        this.temporalAntiAliasing = new TemporalAntiAliasingPass(gpu, scene);
        this.weather = new WeatherPass(gpu, scene);
        this.post = new PostProcessPass(gpu, scene);
        this.hands = new HandLayerPass(gpu, scene);
        this.warp = new FrameWarpPass(gpu, scene);
        this.generationInputs = new GenerationInputsPass(gpu, scene);
    }

    /** Of all that are as large as the display. */
    long imageBytes() {
        return this.weather.imageBytes() + this.post.imageBytes() + this.hands.imageBytes() + this.warp.imageBytes()
                + this.generationInputs.imageBytes();
    }

    /** Frees those images. The pipelines stay. */
    void release() {
        this.weather.release();
        this.post.release();
        this.hands.release();
        this.warp.release();
        this.generationInputs.release();
    }

    @Override
    public void close() {
        this.skyPalette.close();
        this.endBeams.close();
        this.wakeStep.close();
        this.wakeSlope.close();
        this.screen.values().forEach(ScreenPass::close);
        this.composite.close();
        this.temporalAntiAliasing.close();
        this.weather.close();
        this.post.close();
        this.hands.close();
        this.warp.close();
        this.generationInputs.close();
    }
}
