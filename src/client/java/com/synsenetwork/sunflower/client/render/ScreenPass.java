package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vk.ComputePipeline;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.VkContext;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A shader that looks along the camera ray of every pixel of its outputs and only differs from the others in the images
 * it reads and writes.
 */
final class ScreenPass implements AutoCloseable {
    /** The shaders, in the order they run. */
    enum Shader {
        /** Traces the camera rays. */
        GBUFFER("gbuffer", List.of(), List.of(
                Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.MOTION_VECTORS, Target.SURFACE_META,
                Target.REFRACTION, Target.DEPTH, Target.EMISSION, Target.MATERIAL, Target.FOLIAGE_SUN_OFFSET), false),
        /** Traces a shadow ray from each surface to the sun. */
        SUN_SHADOW("sun_shadow", concat(FrameTargets.SURFACE, List.of(Target.FOLIAGE_SUN_OFFSET)),
                List.of(Target.SUN_SHADOW), false),
        /** Finds the water, glass and particles in front of each surface, lights them and traces what they reflect. */
        TRANSLUCENCY("translucency", FrameTargets.SURFACE, List.of(Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL),
                false),
        /** Picks an emissive block for each surface, from a few random ones and from last frame's pick. */
        RESTIR_DI_TEMPORAL("restir_di_temporal", FrameTargets.SURFACE, List.of(), true),
        /** Picks again among the neighbours' picks, and lights the surface with the result. */
        RESTIR_DI_SPATIAL("restir_di_spatial", FrameTargets.SURFACE,
                List.of(Target.EMISSIVE_DIFFUSE, Target.EMISSIVE_SPECULAR), true),
        /**
         * Traces light that comes by way of another surface or from the sky and that a surface reflects evenly, and
         * adds that of emissive blocks.
         */
        GI_DIFFUSE("gi_diffuse", concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_DIFFUSE)),
                List.of(Target.DIFFUSE), false),
        /** The same for the reflections on glossy surfaces. */
        GI_SPECULAR("gi_specular", concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_SPECULAR)),
                List.of(Target.SPECULAR), false),
        /** Follows light from one of 25 pixels to the next, for the {@link RadianceCache}. */
        RADIANCE_CACHE_UPDATE("radiance_cache_update",
                concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_DIFFUSE, Target.SUN_SHADOW)), List.of(), List.of(),
                false, 5),
        /** Marches through the air for lightshafts, the glow around lights, the Nether's storm and the End's beams. */
        VOLUMETRIC("volumetric", List.of(Target.VIEW_Z, Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL),
                List.of(Target.VOLUMETRICS, Target.LIGHT_FOG), false),
        /** Marches through the clouds in front of each surface, a quarter of them a frame. Traces nothing. */
        CLOUDS("camera_clouds", List.of(Target.VIEW_Z), List.of(Target.CLOUDS, Target.CLOUD_RECORD),
                List.of(Target.CLOUDS, Target.CLOUD_RECORD), false, 2);

        private final String file;
        /** In the order of the shader's bindings in set 1. */
        private final List<Target> inputs;
        /** Follow the inputs, as the previous frame left them. */
        private final List<Target> previousInputs;
        /** Follow these. All of the same size, that of the screen if there are none. */
        private final List<Target> outputs;
        /** Whether last frame's and this frame's reservoirs follow the outputs. */
        private final boolean usesReservoirs;
        /** How many texels, of its outputs if there are any, each thread stands for in each direction. */
        private final int blockSize;

        Shader(String file, List<Target> inputs, List<Target> outputs, boolean usesReservoirs) {
            this(file, inputs, List.of(), outputs, usesReservoirs, 1);
        }

        Shader(String file, List<Target> inputs, List<Target> previousInputs, List<Target> outputs,
               boolean usesReservoirs, int blockSize) {
            this.file = file;
            this.inputs = inputs;
            this.previousInputs = previousInputs;
            this.outputs = outputs;
            this.usesReservoirs = usesReservoirs;
            this.blockSize = blockSize;
        }

        private static List<Target> concat(List<Target> first, List<Target> second) {
            List<Target> all = new ArrayList<>(first);
            all.addAll(second);
            return all;
        }
    }

    private final VkContext ctx;
    private final Shader shader;
    private final ComputePipeline pipeline;

    ScreenPass(VkContext ctx, SceneBindings scene, Shader shader) {
        this.ctx = ctx;
        this.shader = shader;

        List<Binding> bindings = new ArrayList<>();
        bindings.addAll(Collections.nCopies(
                shader.inputs.size() + shader.previousInputs.size(),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)));
        bindings.addAll(Collections.nCopies(
                shader.outputs.size(), Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)));
        if (shader.usesReservoirs) {
            bindings.addAll(Collections.nCopies(2, Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)));
        }
        this.pipeline = new ComputePipeline(ctx, shader.file, scene.descriptors, bindings.toArray(Binding[]::new));
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        var descriptors = this.pipeline.descriptors;
        int binding = 0;
        for (Target input : this.shader.inputs) {
            descriptors.image(binding++, targets.image(input).view, 0);
        }
        for (Target input : this.shader.previousInputs) {
            descriptors.image(binding++, targets.previousImage(input).view, 0);
        }
        for (Target output : this.shader.outputs) {
            descriptors.image(binding++, targets.image(output).view, 0);
        }
        if (this.shader.usesReservoirs) {
            descriptors.buffer(binding++, targets.previousReservoirs(frame));
            descriptors.buffer(binding, targets.reservoirs(frame));
        }

        var outputs = this.shader.outputs;
        int width = outputs.isEmpty() ? targets.width() : targets.image(outputs.getFirst()).width;
        int height = outputs.isEmpty() ? targets.height() : targets.image(outputs.getFirst()).height;
        this.pipeline.dispatch(cb, frame,
                Math.ceilDiv(width, this.shader.blockSize), Math.ceilDiv(height, this.shader.blockSize));
        this.ctx.profiler.mark(cb, this.shader.file);
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
