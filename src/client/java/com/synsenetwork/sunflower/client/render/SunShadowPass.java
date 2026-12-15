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

/** Traces a shadow ray from each surface in the G-buffer to the sun, see {@code sun_shadow.slang}. */
final class SunShadowPass implements AutoCloseable {
    /** In the order of the shader's bindings, from {@link SceneBindings#COUNT} on; the output follows them. */
    private static final List<Target> INPUTS = List.of(
            Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.SURFACE_META);
    private static final int OUTPUT_BINDING = SceneBindings.COUNT + INPUTS.size();

    private final SceneBindings scene;
    private final ComputePipeline pipeline;

    SunShadowPass(VkContext ctx, SceneBindings scene) {
        this.scene = scene;

        List<Binding> bindings = new ArrayList<>(scene.layout());
        bindings.addAll(Collections.nCopies(INPUTS.size(), Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)));
        bindings.add(Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
        this.pipeline = new ComputePipeline(ctx, "sun_shadow", 0, bindings.toArray(Binding[]::new));
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        this.scene.write(this.pipeline.descriptors, frame);
        for (int i = 0; i < INPUTS.size(); i++) {
            this.pipeline.descriptors.image(frame, SceneBindings.COUNT + i, targets.image(INPUTS.get(i)).view, 0);
        }
        this.pipeline.descriptors.image(frame, OUTPUT_BINDING, targets.image(Target.SUN_SHADOW).view, 0);

        this.pipeline.dispatch(cb, frame, targets.width(), targets.height());
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
