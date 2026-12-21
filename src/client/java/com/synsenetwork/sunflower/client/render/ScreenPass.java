package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A shader that looks along the camera ray of every pixel of its outputs and only differs from the others in the images
 * it reads and writes.
 */
final class ScreenPass implements AutoCloseable {
    /** Which reservoirs of emissive blocks a shader uses: the previous frame's, this frame's, or one after the other. */
    private enum Reservoirs {
        NONE, PREVIOUS, CURRENT, BOTH
    }

    /** The shaders, in the order they run. */
    enum Shader {
        /** {@code DebugView.WIREFRAME}: draws the triangles of the BLASes, in place of all others and the composite. */
        WIREFRAME("geometry/wireframe_pass", List.of(), List.of(Target.DEBUG, Target.DEPTH), Reservoirs.NONE),
        /** Traces the camera rays. Only while rain may leave puddles, see {@code FrameView.rainPuddles}. */
        GBUFFER("geometry/gbuffer_pass", List.of(), List.of(
                Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.MOTION_VECTORS, Target.SURFACE_META,
                Target.REFRACTION, Target.DEPTH, Target.EMISSION, Target.MATERIAL, Target.FOLIAGE_SUN_OFFSET,
                Target.TRANSLUCENT_ADD),
                Reservoirs.NONE),
        /** The same in all other frames, without the puddles and the registers that they take. */
        GBUFFER_DRY("geometry/gbuffer_dry_pass", GBUFFER),
        /** Traces a shadow ray from each surface to the sun. */
        SUN_SHADOW("lighting/sun/sun_shadow_pass", concat(FrameTargets.SURFACE, List.of(Target.FOLIAGE_SUN_OFFSET)),
                List.of(Target.SUN_SHADOW, Target.SUN_PENUMBRA), Reservoirs.NONE),
        /** Finds light on the water and glass in front of one pixel per block for the radiance cache. */
        TRANSLUCENT_LIGHT("translucency/translucent_light_pass",
                concat(FrameTargets.SURFACE, List.of(Target.TRANSLUCENT_ADD)), List.of(), Reservoirs.NONE),
        /** Picks an emissive block for each surface, from a few random ones and from last frame's pick. */
        RESTIR_DI_TEMPORAL("lighting/emissive/restir_di_temporal_pass", FrameTargets.SURFACE,
                List.of(Target.LIGHT_CONFIDENCE), List.of(), Reservoirs.BOTH, 1),
        /**
         * Picks again among the neighbours' picks, and lights the surface with the result. Keeps the pick of one pixel
         * in every square.
         */
        RESTIR_DI_SPATIAL("lighting/emissive/restir_di_spatial_pass", FrameTargets.SURFACE,
                List.of(Target.EMISSIVE_DIFFUSE, Target.SPECULAR, Target.LIGHT_SAMPLE), Reservoirs.CURRENT),
        /** Finds the water, glass and particles in front of each surface, lights them and traces what they reflect. */
        TRANSLUCENCY("translucency/translucency_pass", FrameTargets.SURFACE,
                List.of(Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL, Target.PICTURE_MOTION),
                Reservoirs.NONE),
        /**
         * Traces light that comes by way of another surface or from the sky and that a surface reflects evenly, and
         * adds that of emissive blocks.
         */
        GI_DIFFUSE("lighting/indirect/gi_diffuse_pass",
                concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_DIFFUSE, Target.SUN_SHADOW)),
                List.of(Target.DIFFUSE), Reservoirs.NONE),
        /** The same for the reflections on glossy surfaces. */
        GI_SPECULAR("lighting/indirect/gi_specular_pass",
                FrameTargets.SURFACE,
                List.of(Target.SPECULAR), Reservoirs.NONE),
        /**
         * Follows light from one pixel of each block to the next, for the {@code RadianceCache}. The frame decides how
         * large the blocks are, see {@code FrameView.cachePathSpacing}.
         */
        RADIANCE_CACHE_UPDATE("lighting/radiance_cache/radiance_cache_update_pass",
                concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_DIFFUSE, Target.SUN_SHADOW)), List.of(),
                Reservoirs.NONE),
        /** Finds out which cells of the next one can be seen. Traces nothing. */
        AIR_REACH("air/air_reach_pass", List.of(Target.VIEW_Z), List.of(Target.AIR_REACH), Reservoirs.NONE),
        /** Widens that by the columns next to each one, once for all slices of the column. Traces nothing. */
        AIR_VISIBILITY("air/air_visibility_pass", List.of(Target.AIR_REACH), List.of(Target.AIR_VISIBILITY),
                Reservoirs.NONE),
        /** Traces shadow rays from the air to the sun and to emissive blocks, for a grid of cells before the camera. */
        AIR_LIGHT("air/air_light_pass", List.of(Target.VIEW_Z, Target.AIR_VISIBILITY),
                List.of(Target.AIR_SUNLIGHT, Target.AIR_GLOW), List.of(Target.AIR_SUNLIGHT, Target.AIR_GLOW),
                Reservoirs.NONE, 1),
        /**
         * Marches through that grid for lightshafts, the glow around lights, the Nether's storm and the End's beams.
         * Traces nothing.
         */
        VOLUMETRIC("air/volumetric_pass", List.of(Target.VIEW_Z, Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL,
                Target.AIR_SUNLIGHT, Target.AIR_GLOW), List.of(Target.VOLUMETRICS, Target.LIGHT_FOG), Reservoirs.NONE),
        /** Marches through the clouds in front of each surface, a quarter of them a frame. Traces nothing. */
        CAMERA_CLOUDS("sky/camera_clouds_pass", List.of(Target.VIEW_Z), List.of(Target.CLOUDS, Target.CLOUD_RECORD),
                List.of(Target.CLOUDS, Target.CLOUD_RECORD), Reservoirs.NONE, 2),
        /**
         * Lights one pixel of every square once more with the emissive block that the previous frame had kept for it,
         * to find out where that light has changed.
         */
        LIGHT_CHANGE("lighting/emissive/light_change_pass",
                concat(FrameTargets.SURFACE, List.of(Target.DIFFUSE, Target.LIGHT_SAMPLE)),
                List.of(Target.LIGHT_SAMPLE), List.of(Target.LIGHT_CHANGE), Reservoirs.PREVIOUS, 1),
        /** Turns that into how much of the past the denoiser may keep. Traces nothing. */
        LIGHT_CONFIDENCE("lighting/emissive/light_confidence_pass",
                List.of(Target.MOTION_VECTORS, Target.LIGHT_CHANGE), List.of(Target.LIGHT_CONFIDENCE),
                List.of(Target.LIGHT_CONFIDENCE), Reservoirs.NONE, 1);

        private final String file;
        /** In the order of the shader's bindings in set 1. */
        private final List<Target> inputs;
        /** Follow the inputs, as the previous frame left them. */
        private final List<Target> previousInputs;
        /** Follow these. The first one's size is how many threads there are, the screen's if there are none. */
        private final List<Target> outputs;
        /** Follow the outputs. */
        private final Reservoirs reservoirs;
        /**
         * How many texels, of its outputs if there are any, each thread stands for in each direction, unless
         * {@code record} is told this frame's number.
         */
        private final int blockSize;

        Shader(String file, List<Target> inputs, List<Target> outputs, Reservoirs reservoirs) {
            this(file, inputs, List.of(), outputs, reservoirs, 1);
        }

        /** Another shader for the images of {@code other}. */
        Shader(String file, Shader other) {
            this(file, other.inputs, other.previousInputs, other.outputs, other.reservoirs, other.blockSize);
        }

        Shader(String file, List<Target> inputs, List<Target> previousInputs, List<Target> outputs,
               Reservoirs reservoirs, int blockSize) {
            this.file = file;
            this.inputs = inputs;
            this.previousInputs = previousInputs;
            this.outputs = outputs;
            this.reservoirs = reservoirs;
            this.blockSize = blockSize;
        }

        /** What F3 counts the shader's time as. */
        private Section section() {
            return switch (this) {
                case WIREFRAME, GBUFFER, GBUFFER_DRY -> Section.GEOMETRY;
                default -> Section.LIGHTING;
            };
        }

        private static List<Target> concat(List<Target> first, List<Target> second) {
            List<Target> all = new ArrayList<>(first);
            all.addAll(second);
            return all;
        }
    }

    private final SunflowerVulkanContext ctx;
    private final Shader shader;
    private final ComputePipeline pipeline;

    ScreenPass(SunflowerVulkanContext ctx, SceneBindings scene, Shader shader) {
        this.ctx = ctx;
        this.shader = shader;

        List<Binding> bindings = new ArrayList<>();
        for (Target input : Shader.concat(shader.inputs, shader.previousInputs)) {
            bindings.add(Binding.single(input.isVolume()
                    ? VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                    : VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE));
        }
        bindings.addAll(Collections.nCopies(
                shader.outputs.size(), Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)));
        if (shader.reservoirs != Reservoirs.NONE) {
            bindings.addAll(Collections.nCopies(shader.reservoirs == Reservoirs.BOTH ? 2 : 1,
                    Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)));
        }
        // Hardly anyone looks at the wireframe, so only those who do wait for its shader.
        Binding[] layout = bindings.toArray(Binding[]::new);
        this.pipeline = shader == Shader.WIREFRAME
                ? ComputePipeline.onFirstUse(ctx, shader.file, scene.descriptors, layout)
                : new ComputePipeline(ctx, shader.file, scene.descriptors, layout);
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        this.record(cb, frame, targets, this.shader.blockSize);
    }

    /** @param blockSize how many texels each thread stands for in each direction in this frame */
    void record(VkCommandBuffer cb, int frame, FrameTargets targets, int blockSize) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        long linear = ((VulkanGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)).vkSampler();
        int binding = 0;
        for (Target input : this.shader.inputs) {
            descriptors.image(binding++, targets.image(input).view, input.isVolume() ? linear : 0);
        }
        for (Target input : this.shader.previousInputs) {
            descriptors.image(binding++, targets.previousImage(input).view, input.isVolume() ? linear : 0);
        }
        for (Target output : this.shader.outputs) {
            descriptors.image(binding++, targets.image(output).view, 0);
        }
        Reservoirs reservoirs = this.shader.reservoirs;
        if (reservoirs == Reservoirs.PREVIOUS || reservoirs == Reservoirs.BOTH) {
            descriptors.buffer(binding++, targets.previousReservoirs(frame));
        }
        if (reservoirs == Reservoirs.CURRENT || reservoirs == Reservoirs.BOTH) {
            descriptors.buffer(binding, targets.reservoirs(frame));
        }

        List<FrameTargets.Target> outputs = this.shader.outputs;
        int width = outputs.isEmpty() ? targets.width() : targets.image(outputs.getFirst()).width;
        int height = outputs.isEmpty() ? targets.height() : targets.image(outputs.getFirst()).height;
        int depth = outputs.isEmpty() ? 1 : targets.image(outputs.getFirst()).depth;
        this.pipeline.dispatch(cb, frame, Math.ceilDiv(width, blockSize), Math.ceilDiv(height, blockSize), depth);
        this.ctx.profiler.mark(cb, this.shader.section(), this.shader.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
