package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.synsenetwork.sunflower.client.render.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vk.ComputePipeline;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.VkContext;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Lights the G-buffer and writes the finished colour and the debug view, see {@code composite.slang}. */
final class CompositePass implements AutoCloseable {
    private static final int FIRST_INPUT_BINDING = 1;
    /** In the order of the shader's bindings, from {@link #FIRST_INPUT_BINDING} on. */
    private static final List<Target> INPUTS = List.of(
            Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.MOTION_VECTORS, Target.SURFACE_META,
            Target.TRANSLUCENT_ADD, Target.TRANSLUCENT_MUL, Target.SUN_SHADOW);
    private static final int PREVIOUS_COLOR_BINDING = FIRST_INPUT_BINDING + INPUTS.size();
    private static final int COLOR_BINDING = PREVIOUS_COLOR_BINDING + 1;
    private static final int DEBUG_BINDING = COLOR_BINDING + 1;

    private final FrameUniforms uniforms;
    private final ComputePipeline pipeline;

    CompositePass(VkContext ctx, FrameUniforms uniforms) {
        this.uniforms = uniforms;

        List<Binding> bindings = new ArrayList<>();
        bindings.add(Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER));
        bindings.addAll(Collections.nCopies(INPUTS.size(), Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)));
        bindings.add(Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER));
        bindings.add(Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
        bindings.add(Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
        this.pipeline = new ComputePipeline(ctx, "composite", 0, bindings.toArray(Binding[]::new));
    }

    void record(VkCommandBuffer cb, int frame, FrameTargets targets) {
        var descriptors = this.pipeline.descriptors;
        var linear = (VulkanGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

        descriptors.buffer(frame, 0, this.uniforms.buffer(frame));
        for (int i = 0; i < INPUTS.size(); i++) {
            descriptors.image(frame, FIRST_INPUT_BINDING + i, targets.image(INPUTS.get(i)).view, 0);
        }
        descriptors.image(frame, PREVIOUS_COLOR_BINDING, targets.previousColor(frame).view, linear.vkSampler());
        descriptors.image(frame, COLOR_BINDING, targets.color(frame).view, 0);
        descriptors.image(frame, DEBUG_BINDING, targets.image(Target.DEBUG).view, 0);

        this.pipeline.dispatch(cb, frame, targets.width(), targets.height());
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
