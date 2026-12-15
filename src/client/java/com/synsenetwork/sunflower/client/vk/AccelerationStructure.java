package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;

import java.nio.LongBuffer;

/** A bottom or top level acceleration structure and the buffer it lives in. The caller records its build. */
public final class AccelerationStructure implements AutoCloseable {
    private final VkContext ctx;
    private final VkBufferAlloc storage;
    public final long handle;
    /** What TLAS instances refer to a BLAS by. */
    public final long address;

    /** @param size from {@code vkGetAccelerationStructureBuildSizesKHR} */
    public AccelerationStructure(VkContext ctx, String label, int type, long size) {
        this.ctx = ctx;
        this.storage = VkBufferAlloc.deviceLocal(ctx, label, size,
                KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
                        | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pStructure = stack.mallocLong(1);
            ctx.check(KHRAccelerationStructure.vkCreateAccelerationStructureKHR(ctx.vkDevice(),
                    VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
                            .buffer(this.storage.handle)
                            .size(size)
                            .type(type), null, pStructure), "Failed to create acceleration structure " + label);
            this.handle = pStructure.get(0);
            this.address = KHRAccelerationStructure.vkGetAccelerationStructureDeviceAddressKHR(ctx.vkDevice(),
                    VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default()
                            .accelerationStructure(this.handle));
        }
        ctx.label(KHRAccelerationStructure.VK_OBJECT_TYPE_ACCELERATION_STRUCTURE_KHR, this.handle,
                "Sunflower " + label);
    }

    @Override
    public void close() {
        this.ctx.queueForDestroy(() ->
                KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(this.ctx.vkDevice(), this.handle, null));
        this.storage.close();
    }
}
