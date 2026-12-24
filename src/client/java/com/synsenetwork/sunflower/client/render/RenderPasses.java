package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
import com.synsenetwork.sunflower.client.render.environment.WeatherPass;
import com.synsenetwork.sunflower.client.render.framegen.GenerationInputsPass;
import com.synsenetwork.sunflower.client.render.hand.HandLayerPass;
import com.synsenetwork.sunflower.client.render.post.PostProcessPass;
import com.synsenetwork.sunflower.client.render.post.SelectionOutlinePass;
import com.synsenetwork.sunflower.client.render.post.TemporalAntiAliasingPass;
import com.synsenetwork.sunflower.client.render.warp.FrameWarpPass;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.pipeline.AddressComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Passes keep their descriptors and images across shader reloads. */
final class RenderPasses implements AutoCloseable {
    /** What has been created so far, to close it all should a later one fail. */
    private final List<Runnable> closers = new ArrayList<>();

    final AddressComputePipeline wavingUpdate;
    final ComputePipeline skyPalette;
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
    final SelectionOutlinePass selectionOutline;

    /** @throws RuntimeException if any shader fails to load, with everything created before it closed again */
    RenderPasses(SunflowerVulkanContext ctx, SceneBindings scene) {
        try {
            this.wavingUpdate =
                    new AddressComputePipeline(ctx, WavingFoliage.SHADER, WavingFoliage.PUSH_CONSTANT_BYTES);
            this.closers.add(this.wavingUpdate::close);
            this.skyPalette = new ComputePipeline(ctx, "sky/sky_palette_pass", scene.descriptors, Binding.BUFFER);
            this.closers.add(this.skyPalette::close);
            this.wakeStep = ComputePipeline.withPushConstants(ctx, Wakes.STEP_SHADER, scene.descriptors,
                    Wakes.STEP_CONSTANT_BYTES, Binding.UNIFORMS, Binding.IMAGE, Binding.OUTPUT);
            this.closers.add(this.wakeStep::close);
            this.wakeSlope = new ComputePipeline(ctx, Wakes.SLOPE_SHADER, scene.descriptors,
                    Binding.UNIFORMS, Binding.IMAGE, Binding.OUTPUT);
            this.closers.add(this.wakeSlope::close);
            for (Shader shader : Shader.values()) {
                ScreenPass pass = new ScreenPass(ctx, scene, shader);
                this.closers.add(pass::close);
                this.screen.put(shader, pass);
            }
            this.composite = new CompositePass(ctx, scene);
            this.closers.add(this.composite::close);
            this.temporalAntiAliasing = new TemporalAntiAliasingPass(ctx, scene);
            this.closers.add(this.temporalAntiAliasing::close);
            this.weather = new WeatherPass(ctx, scene);
            this.closers.add(this.weather::close);
            this.post = new PostProcessPass(ctx, scene);
            this.closers.add(this.post::close);
            this.hands = new HandLayerPass(ctx, scene);
            this.closers.add(this.hands::close);
            this.warp = new FrameWarpPass(ctx, scene);
            this.closers.add(this.warp::close);
            this.generationInputs = new GenerationInputsPass(ctx, scene);
            this.closers.add(this.generationInputs::close);
            this.selectionOutline = new SelectionOutlinePass(ctx);
            this.closers.add(this.selectionOutline::close);
        } catch (RuntimeException e) {
            this.close();
            throw e;
        }
    }

    @Override
    public void close() {
        this.closers.forEach(Runnable::run);
        this.closers.clear();
    }
}
