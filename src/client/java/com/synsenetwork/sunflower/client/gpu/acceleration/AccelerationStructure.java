package com.synsenetwork.sunflower.client.gpu.acceleration;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;

import java.nio.LongBuffer;

/**
 * What rays find triangles with, and the memory it lives in. It is empty until a {@link BlasBatch} or an
 * {@link InstancedStructure} builds it.
 */
public final class AccelerationStructure implements AutoCloseable {
    private final Gpu gpu;
    private final SunflowerBuffer storage;
    public final long handle;
    /** By which the instances of an {@link InstancedStructure} refer to it. */
    public final long address;
    public final long sizeBytes;
    private boolean closed;

    /** A BLAS, which holds triangles, of a size from {@link BlasBatch#measure} or larger. */
    public static AccelerationStructure ofTriangles(Gpu gpu, String label, long sizeBytes) {
        return new AccelerationStructure(
                gpu, label, KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, sizeBytes);
    }

    /** A TLAS, which holds instances of others. */
    static AccelerationStructure ofInstances(Gpu gpu, String label, long sizeBytes) {
        return new AccelerationStructure(
                gpu, label, KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR, sizeBytes);
    }

    private AccelerationStructure(Gpu gpu, String label, int type, long sizeBytes) {
        this.gpu = gpu;
        this.sizeBytes = sizeBytes;
        this.storage = SunflowerBuffer.deviceLocal(gpu, label, sizeBytes, BufferUse.ACCELERATION_STRUCTURE);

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
