package com.synsenetwork.sunflower.client.gpu.pipeline;

import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

/**
 * What a shader finds at one place of a descriptor set. The {@code i}th that a pipeline gets is its binding {@code i}.
 *
 * @param type  {@code VkDescriptorType}, for this package
 * @param count above 1 for an array, of which shaders may only index what was written
 */
public record Binding(int type, int count) {
    public static final Binding UNIFORMS = new Binding(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1);
    public static final Binding BUFFER = new Binding(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1);
    /** Read texel by texel. */
    public static final Binding IMAGE = new Binding(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, 1);
    /** Read between its texels, with a sampler. */
    public static final Binding SAMPLED = new Binding(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1);
    /** Written, and read if the shader declares it so. */
    public static final Binding OUTPUT = new Binding(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1);
    public static final Binding ACCELERATION_STRUCTURE =
            new Binding(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR, 1);

    /** For a {@link TextureArray}. */
    public static Binding textures(int capacity) {
        return new Binding(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, capacity);
    }
}
