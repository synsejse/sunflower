package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.scene.LightGrid;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.vk.DescriptorSets;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.NoiseTexture;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import com.synsenetwork.sunflower.client.vk.VkContext;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

/**
 * Descriptor set 0 of all passes, declared in {@code frame.slang}, {@code tracing.slang}, {@code lights.slang},
 * {@code noise_texture.slang} and {@code scene_effects.slang}. It outlives the pipelines, which reloading the shaders
 * replaces.
 */
final class SceneBindings implements AutoCloseable {
    private final FrameUniforms uniforms;
    private final TlasBuilder tlas;
    private final TextureTable textures;
    private final LightGrid lights;
    private final NoiseTexture noise;
    // --- Milestone #9 ---
    private final SceneEffects effects;
    // --- End of Milestone #9 ---
    final DescriptorSets descriptors;

    SceneBindings(VkContext ctx, FrameUniforms uniforms, TlasBuilder tlas, TextureTable textures, LightGrid lights,
                  NoiseTexture noise, SceneEffects effects) {
        this.uniforms = uniforms;
        this.tlas = tlas;
        this.textures = textures;
        this.lights = lights;
        this.noise = noise;
        // --- Milestone #9 ---
        this.effects = effects;
        // --- End of Milestone #9 ---
        this.descriptors = new DescriptorSets(ctx, VK12.VK_SHADER_STAGE_COMPUTE_BIT,
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.array(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, textures.capacity()),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
                // --- Milestone #9 ---
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER));
    }

    /** Needed every frame because all of it but the uniforms may have been recreated. */
    void write(int frame) {
        this.descriptors.buffer(frame, 0, this.uniforms.buffer(frame));
        this.descriptors.accelerationStructure(frame, 1, this.tlas.structure(frame));
        this.descriptors.buffer(frame, 2, this.tlas.records(frame));
        this.textures.write(this.descriptors, frame, 3);
        this.descriptors.buffer(frame, 4, this.lights.buffer(frame));
        this.noise.write(this.descriptors, frame, 5);
        // --- Milestone #9 ---
        this.descriptors.buffer(frame, 6, this.effects.buffer(frame));
        // --- End of Milestone #9 ---
    }

    @Override
    public void close() {
        this.descriptors.close();
    }
}
