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

/** Traces the camera rays into the G-buffer, see {@code gbuffer.slang}. */
final class GbufferPass implements AutoCloseable {
    /** In the order of the shader's bindings, from {@link SceneBindings#COUNT} on. */
    private static final List<Target> OUTPUTS = List.of(
            Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.MOTION_VECTORS, Target.SURFACE_META,
            Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL, Target.DEPTH);

    private final SceneBindings scene;
    private final ComputePipeline pipeline;

    GbufferPass(VkContext ctx, SceneBindings scene) {
        this.scene = scene;

        List<Binding> bindings = new ArrayList<>(scene.layout());
        bindings.addAll(Collections.nCopies(OUTPUTS.size(), Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)));
        this.pipeline = new ComputePipeline(ctx, "gbuffer", 0, bindings.toArray(Binding[]::new));
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        this.scene.write(this.pipeline.descriptors, frame);
        for (int i = 0; i < OUTPUTS.size(); i++) {
            this.pipeline.descriptors.image(frame, SceneBindings.COUNT + i, targets.image(OUTPUTS.get(i)).view, 0);
        }

        this.pipeline.dispatch(cb, frame, targets.width(), targets.height());
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
