package com.synsenetwork.sunflower.client.gpu.acceleration;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;

import java.nio.LongBuffer;

/** A bottom or top level acceleration structure and its backing storage. The caller records its build. */
public final class AccelerationStructure implements AutoCloseable {
    private final Gpu gpu;
    private final SunflowerBuffer storage;
    public final long handle;
    /** Device address referenced by TLAS instances for BLAS lookups. */
    public final long address;
    public final long sizeBytes;
    private boolean closed;

    /** @param sizeBytes from {@code vkGetAccelerationStructureBuildSizesKHR} */
    public AccelerationStructure(Gpu gpu, String label, int type, long sizeBytes) {
        this.gpu = gpu;
        this.sizeBytes = sizeBytes;
        this.storage = SunflowerBuffer.deviceLocal(gpu, label, sizeBytes,
                KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
                        | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pStructure = stack.mallocLong(1);
            gpu.check(KHRAccelerationStructure.vkCreateAccelerationStructureKHR(gpu.vkDevice(),
                    VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
                            .buffer(this.storage.handle)
                            .size(sizeBytes)
                            .type(type), null, pStructure), "Failed to create acceleration structure " + label);
            this.handle = pStructure.get(0);

            this.address = KHRAccelerationStructure.vkGetAccelerationStructureDeviceAddressKHR(gpu.vkDevice(),
                    VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default()
                            .accelerationStructure(this.handle));
        }

        gpu.label(KHRAccelerationStructure.VK_OBJECT_TYPE_ACCELERATION_STRUCTURE_KHR, this.handle,
                "Sunflower " + label);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.gpu.queueForDestroy(() ->
                KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(this.gpu.vkDevice(), this.handle, null));
        this.storage.close();
    }
}
