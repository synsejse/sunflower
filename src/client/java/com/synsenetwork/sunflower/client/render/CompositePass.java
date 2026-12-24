package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lights the G-buffer, lays fog over it and writes the scene's linear light and the debug view, see {@code
 * composite_pass.slang}.
 */
final class CompositePass implements AutoCloseable {
    /** In the order of the shader's bindings, after {@link FrameTargets#SURFACE}. */
    private static final List<Target> INPUTS = List.of(
            Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL, Target.SUN_SHADOW, Target.EMISSIVE_DIFFUSE,
            Target.DIFFUSE, Target.SPECULAR, Target.VOLUMETRICS, Target.LIGHT_FOG,
            Target.EMISSION, Target.MATERIAL, Target.CLOUDS, Target.CLOUD_RECORD, Target.LIGHT_CONFIDENCE);
    private static final int FIRST_INPUT_BINDING = FrameTargets.SURFACE.size();
    private static final int PREVIOUS_COLOR_BINDING = FIRST_INPUT_BINDING + INPUTS.size();
    private static final int COLOR_BINDING = PREVIOUS_COLOR_BINDING + 1;
    private static final int DEBUG_BINDING = COLOR_BINDING + 1;
    private static final int PICTURE_MOTION_BINDING = DEBUG_BINDING + 1;
    private static final int DIRECTION_BINDING = PICTURE_MOTION_BINDING + 1;
    private static final int MOD_SKY_BINDING = DIRECTION_BINDING + 1;
    private static final int CONSTANT_BYTES = Integer.BYTES;

    private final SunflowerVulkanContext ctx;
    private final ComputePipeline pipeline;

    CompositePass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;

        List<Binding> bindings = new ArrayList<>();
        bindings.addAll(Collections.nCopies(PREVIOUS_COLOR_BINDING, Binding.IMAGE));
        bindings.add(Binding.SAMPLED);
        bindings.add(Binding.OUTPUT);
        bindings.add(Binding.OUTPUT);
        bindings.add(Binding.IMAGE);
        bindings.add(Binding.IMAGE);
        bindings.add(Binding.SAMPLED);
        this.pipeline = ComputePipeline.withPushConstants(ctx, "post/composite_pass", scene.descriptors,
                CONSTANT_BYTES, bindings.toArray(Binding[]::new));
    }

    /**
     * @param smooth what to read in place of some targets, empty for a debug view of the noisy ones
     * @param modSky see {@link ModSky#view}
     */
    void record(VkCommandBuffer cb, int frame, FrameTargets targets, Map<Target, SunflowerImage> smooth, long modSky) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        for (int i = 0; i < FIRST_INPUT_BINDING; i++) {
            descriptors.image(i, targets.image(FrameTargets.SURFACE.get(i)));
        }
        for (int i = 0; i < INPUTS.size(); i++) {
            Target input = INPUTS.get(i);
            if (input == Target.EMISSIVE_DIFFUSE && targets.sceneLight() == targets.image(input)) {
                // Only the ReSTIR debug view samples raw DI. Keep the output out of the sampled bindings.
                input = Target.DIFFUSE;
            }
            descriptors.image(FIRST_INPUT_BINDING + i, smooth.getOrDefault(input, targets.image(input)));
        }
        descriptors.image(PREVIOUS_COLOR_BINDING, targets.previousImage(Target.SCENE_LIGHT));
        descriptors.image(COLOR_BINDING, targets.sceneLight());
        descriptors.image(DEBUG_BINDING, targets.image(Target.DEBUG));
        descriptors.image(PICTURE_MOTION_BINDING, targets.image(Target.PICTURE_MOTION));
        descriptors.image(DIRECTION_BINDING,
                smooth.getOrDefault(Target.DIFFUSE_DIRECTION, targets.image(Target.DIFFUSE_DIRECTION)));
        boolean showsModSky = modSky != VK12.VK_NULL_HANDLE;
        descriptors.image(MOD_SKY_BINDING, showsModSky ? modSky : targets.previousImage(Target.SCENE_LIGHT).view);

        this.pipeline.dispatch(cb, frame, targets.width(), targets.height(), new int[]{showsModSky ? 1 : 0});
        this.ctx.profiler.mark(cb, Section.POST, "composite");
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
