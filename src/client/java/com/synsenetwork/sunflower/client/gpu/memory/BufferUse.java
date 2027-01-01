package com.synsenetwork.sunflower.client.gpu.memory;

import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK14;

/** What a buffer is for. */
public enum BufferUse {
    /** Bound as {@code Binding.UNIFORMS}. */
    UNIFORMS(VK14.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT),
    /** Bound as {@code Binding.BUFFER}. */
    STORAGE(VK14.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT),
    /** Shaders, or builds for their scratch memory, find it through {@link SunflowerBuffer#address}. */
    ADDRESS(VK14.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK14.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT),
    /** Builds of acceleration structures read vertices, indices or instances there, through the address too. */
    BUILD_INPUT(KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR
            | VK14.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT),
    /** The memory of an acceleration structure itself. */
    ACCELERATION_STRUCTURE(KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
            | VK14.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT),
    COPY_SOURCE(VK14.VK_BUFFER_USAGE_TRANSFER_SRC_BIT),
    COPY_TARGET(VK14.VK_BUFFER_USAGE_TRANSFER_DST_BIT);

    private final int vulkan;

    BufferUse(int vulkan) {
        this.vulkan = vulkan;
    }

    /** {@code VkBufferUsageFlags} */
    static int flags(BufferUse... uses) {
        int flags = 0;
        for (BufferUse use : uses) {
            flags |= use.vulkan;
        }
        return flags;
    }
}
