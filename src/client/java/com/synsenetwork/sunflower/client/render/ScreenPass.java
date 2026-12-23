package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A shader that looks along the camera ray of every pixel of its outputs and only differs from the others in the images
 * it reads and writes.
 */
final class ScreenPass implements AutoCloseable {
    /** The reservoirs that a shader uses: those of emissive blocks or of paths. */
    private enum Reservoirs {
        NONE, EMISSIVE, PATHS
    }

    /** The shaders, in the order they run. */
    enum Shader {
        /** {@code DebugView.WIREFRAME}: draws the triangles of the BLASes, in place of all others and the composite. */
        WIREFRAME("geometry/wireframe_pass", List.of(), List.of(Target.DEBUG, Target.DEPTH), Reservoirs.NONE),
        /** Traces the camera rays. Only while rain may leave puddles, see {@code FrameView.rainPuddles}. */
        GBUFFER("geometry/gbuffer_pass", List.of(), List.of(
                Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.MOTION_VECTORS, Target.SURFACE_META,
                Target.REFRACTION, Target.DEPTH, Target.EMISSION, Target.MATERIAL, Target.TRANSLUCENT_ADD),
                Reservoirs.NONE),
        /** The same in all other frames, without the puddles and the registers that they take. */
        GBUFFER_DRY("geometry/gbuffer_dry_pass", GBUFFER),
        /** Finds the edges at which the denoiser may keep the past of another surface. Traces nothing. */
        HISTORY_TOLERANCE("lighting/history_tolerance_pass", List.of(Target.VIEW_Z, Target.MOTION_VECTORS),
                List.of(Target.HISTORY_TOLERANCE), Reservoirs.NONE),
        /** Traces a shadow ray from each surface to the sun. */
        SUN_SHADOW("lighting/sun/sun_shadow_pass", FrameTargets.SURFACE,
                List.of(Target.SUN_SHADOW, Target.SUN_PENUMBRA), Reservoirs.NONE),
        /** Finds the light on the water or glass that shows most in each square of pixels. */
        LAYER_LIGHT("translucency/layer_light_pass", concat(FrameTargets.SURFACE, List.of(Target.TRANSLUCENT_ADD)),
                List.of(Target.LAYER_LIGHT, Target.LAYER_NORMAL, Target.LAYER_DEPTH, Target.LAYER_MOTION),
                Reservoirs.NONE),
        /** The same for what that mirrors, except for the light of the sun. */
        MIRROR_LIGHT("translucency/mirror_light_pass", List.of(Target.LAYER_NORMAL, Target.LAYER_DEPTH),
                List.of(Target.MIRROR_LIGHT, Target.MIRROR_NORMAL, Target.MIRROR_DEPTH, Target.MIRROR_MOTION),
                Reservoirs.NONE),
        /** Picks an emissive block for each surface, from a few random ones and from last frame's pick. */
        RESTIR_DI_TEMPORAL("lighting/emissive/restir_di_temporal_pass", FrameTargets.SURFACE,
                List.of(Target.SURFACE_POINT, Target.LIGHT_CONFIDENCE), List.of(Target.SURFACE_POINT),
                Reservoirs.EMISSIVE, 1),
        /**
         * Picks again among the neighbours' picks, and lights the surface with the result. Keeps the pick of one pixel
         * in every square.
         */
        RESTIR_DI_SPATIAL("lighting/emissive/restir_di_spatial_pass",
                concat(FrameTargets.SURFACE, List.of(Target.SURFACE_POINT)),
                List.of(Target.EMISSIVE_DIFFUSE, Target.SPECULAR, Target.LIGHT_SAMPLE, Target.DIFFUSE_DIRECTION),
                Reservoirs.EMISSIVE),
        /**
         * Traces light that comes by way of another surface or from the sky and that a surface reflects evenly, and
         * adds that of emissive blocks. Has to be told which of a frame's rays it traces, see {@code recordRay}.
         */
        GI_DIFFUSE("lighting/indirect/gi_diffuse_pass",
                concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_DIFFUSE)),
                List.of(Target.DIFFUSE, Target.DIFFUSE_DIRECTION), Reservoirs.NONE),
        /**
         * Follows a path for that light and keeps it as a sample, for the next two to share it with the pixels around
         * and the frames to come: ReSTIR PT. Has to be told which of a frame's paths it is, too.
         */
        RESTIR_PT_INITIAL("lighting/indirect/restir_pt_initial_pass", FrameTargets.SURFACE,
                List.of(Target.SURFACE_POINT), Reservoirs.PATHS),
        /** Picks between that sample and the one that the surface had last frame. Traces nothing. */
        RESTIR_PT_TEMPORAL("lighting/indirect/restir_pt_temporal_pass",
                List.of(Target.MOTION_VECTORS, Target.SURFACE_POINT),
                List.of(Target.SURFACE_POINT, Target.LIGHT_CONFIDENCE), List.of(), Reservoirs.PATHS, 1),
        /**
         * Picks again among the neighbours' samples, and lights the surface with the result and with emissive blocks,
         * in the place of {@link #GI_DIFFUSE} and, on rough surfaces, of {@link #GI_SPECULAR}. That has to come before
         * it.
         */
        RESTIR_PT_SPATIAL("lighting/indirect/restir_pt_spatial_pass",
                concat(FrameTargets.SURFACE, List.of(Target.EMISSIVE_DIFFUSE, Target.SURFACE_POINT)),
                List.of(Target.DIFFUSE, Target.DIFFUSE_DIRECTION, Target.SPECULAR), Reservoirs.PATHS),
        /** The same as {@link #GI_DIFFUSE} for the reflections on glossy surfaces. */
        GI_SPECULAR("lighting/indirect/gi_specular_pass",
                FrameTargets.SURFACE,
                List.of(Target.SPECULAR), Reservoirs.NONE),
        /** Finds out which cells of the next one can be seen. Traces nothing. */
        AIR_REACH("air/air_reach_pass", List.of(Target.VIEW_Z), List.of(Target.AIR_REACH), Reservoirs.NONE),
        /** Traces shadow rays from the air to the sun and to emissive blocks, for a grid of cells before the camera. */
        AIR_LIGHT("air/air_light_pass", List.of(Target.VIEW_Z, Target.AIR_REACH),
                List.of(Target.AIR_SUNLIGHT, Target.AIR_GLOW), List.of(Target.AIR_SUNLIGHT, Target.AIR_GLOW),
                Reservoirs.NONE, 1),
        /** Marches through the clouds in front of each surface, a quarter of them a frame. Traces nothing. */
        CAMERA_CLOUDS("sky/camera_clouds_pass", List.of(Target.VIEW_Z), List.of(Target.CLOUDS, Target.CLOUD_RECORD),
                List.of(Target.CLOUDS, Target.CLOUD_RECORD), Reservoirs.NONE, 2),
        /**
         * Lights one pixel of every square once more with the emissive block that the previous frame had kept for it,
         * to find out where that light has changed.
         */
        LIGHT_CHANGE("lighting/emissive/light_change_pass",
                concat(FrameTargets.SURFACE, List.of(Target.DIFFUSE, Target.LIGHT_SAMPLE)),
                List.of(Target.LIGHT_SAMPLE, Target.SURFACE_POINT), List.of(Target.LIGHT_CHANGE), Reservoirs.NONE, 1),
        /** Turns that into how much of the past the denoiser may keep. Traces nothing. */
        LIGHT_CONFIDENCE("lighting/emissive/light_confidence_pass",
                List.of(Target.MOTION_VECTORS, Target.LIGHT_CHANGE), List.of(Target.LIGHT_CONFIDENCE),
                List.of(Target.LIGHT_CONFIDENCE), Reservoirs.NONE, 1),
        /**
         * Finds the water, glass and particles in front of each surface, lights them and traces what they reflect. Has
         * to be given the light that the denoisers have smoothed.
         */
        TRANSLUCENCY("translucency/translucency_pass",
                concat(FrameTargets.SURFACE, List.of(Target.DIFFUSE, Target.SUN_SHADOW,
                        Target.LAYER_LIGHT, Target.LAYER_NORMAL, Target.LAYER_DEPTH,
                        Target.MIRROR_LIGHT, Target.MIRROR_NORMAL, Target.MIRROR_DEPTH)),
                List.of(Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL, Target.PICTURE_MOTION),
                Reservoirs.NONE),
        /**
         * Marches through the grid of the air for lightshafts, the glow around lights, the Nether's storm and the End's
         * beams. Traces nothing.
         */
        VOLUMETRIC("air/volumetric_pass", List.of(Target.VIEW_Z, Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL,
                Target.AIR_SUNLIGHT, Target.AIR_GLOW), List.of(Target.VOLUMETRICS, Target.LIGHT_FOG), Reservoirs.NONE),
        /**
         * Follows light from one pixel of each block to the next, for the {@code RadianceCache} of the next frame. The
         * frame decides how large the blocks are, see {@code FrameView.cachePathSpacing}. Has to be given the light
         * that the denoisers have smoothed.
         */
        RADIANCE_CACHE_UPDATE("lighting/radiance_cache/radiance_cache_update_pass",
                concat(FrameTargets.SURFACE, List.of(Target.DIFFUSE, Target.SUN_SHADOW)), List.of(),
                Reservoirs.NONE);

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
            bindings.add(input.isVolume() ? Binding.SAMPLED : Binding.IMAGE);
        }
        bindings.addAll(Collections.nCopies(shader.outputs.size(), Binding.OUTPUT));
        if (shader.reservoirs != Reservoirs.NONE) {
            bindings.add(Binding.BUFFER);
        }
        Binding[] layout = bindings.toArray(Binding[]::new);
        this.pipeline = switch (shader) {
            // Hardly anyone looks at the wireframe, so only those who do wait for its shader.
            case WIREFRAME -> ComputePipeline.onFirstUse(ctx, shader.file, scene.descriptors, layout);
            case GI_DIFFUSE, RESTIR_PT_INITIAL -> ComputePipeline.withPushConstants(
                    ctx, shader.file, scene.descriptors, Integer.BYTES, layout);
            default -> new ComputePipeline(ctx, shader.file, scene.descriptors, layout);
        };
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        this.record(cb, frame, targets, this.shader.blockSize);
    }

    /** @param blockSize how many texels each thread stands for in each direction in this frame */
    void record(VkCommandBuffer cb, int frame, FrameTargets targets, int blockSize) {
        this.record(cb, frame, targets, blockSize, Map.of());
    }

    /** @param smooth what to read in place of some inputs, see {@code FrameDenoisers.outputs} */
    void record(VkCommandBuffer cb, int frame, FrameTargets targets, Map<Target, SunflowerImage> smooth) {
        this.record(cb, frame, targets, this.shader.blockSize, smooth);
    }

    /** @see #record(VkCommandBuffer, int, FrameTargets, int) */
    void record(VkCommandBuffer cb, int frame, FrameTargets targets, int blockSize,
                Map<Target, SunflowerImage> smooth) {
        this.bind(frame, targets, smooth);

        List<Target> outputs = this.shader.outputs;
        // All images of the surfaces are as large as the screen.
        SunflowerImage covered = targets.image(outputs.isEmpty() ? Target.VIEW_Z : outputs.getFirst());
        this.pipeline.dispatch(cb, frame,
                Math.ceilDiv(covered.width, blockSize), Math.ceilDiv(covered.height, blockSize), covered.depth);
        this.ctx.profiler.mark(cb, this.shader.section(), this.shader.name().toLowerCase(Locale.ROOT));
    }

    /**
     * Traces one of the rays that each pixel gets with {@link Shader#GI_DIFFUSE} or {@link Shader#RESTIR_PT_INITIAL}.
     *
     * @param ray counts from 0, and each one adds to what those before it have written
     */
    void recordRay(VkCommandBuffer cb, int frame, FrameTargets targets, int ray) {
        this.bind(frame, targets, Map.of());
        this.pipeline.dispatch(cb, frame, targets.width(), targets.height(), new int[]{ray});
        this.ctx.profiler.mark(cb, this.shader.section(), this.shader.name().toLowerCase(Locale.ROOT));
    }

    private void bind(int frame, FrameTargets targets, Map<Target, SunflowerImage> smooth) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        int binding = 0;
        for (Target input : this.shader.inputs) {
            SunflowerImage image = smooth.get(input);
            descriptors.image(binding++, image != null ? image : targets.image(input));
        }
        for (Target input : this.shader.previousInputs) {
            descriptors.image(binding++, targets.previousImage(input));
        }
        for (Target output : this.shader.outputs) {
            descriptors.image(binding++, targets.image(output));
        }
        switch (this.shader.reservoirs) {
            case NONE -> {
            }
            case EMISSIVE -> descriptors.buffer(binding, targets.diReservoirs());
            case PATHS -> descriptors.buffer(binding, targets.ptReservoirs());
        }
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
