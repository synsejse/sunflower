package com.synsenetwork.sunflower.client.gpu.memory;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCreateInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/** A buffer with its own VMA allocation. Closing it is safe while submitted frames still read it. */
public final class SunflowerBuffer implements AutoCloseable {
    private final Gpu gpu;
    private final long allocation;
    private final long mapped;
    private final int memoryType;
    public final long handle;
    public final long sizeBytes;
    /** Unsigned 64-bit device address, or 0 without a use that needs it. */
    public final long address;
    private boolean closed;

    /** @param hostAccess how the CPU gets at it, one of VMA's {@code HOST_ACCESS} flags, or 0 if it doesn't */
    private SunflowerBuffer(Gpu gpu, String label, long sizeBytes, int hostAccess, BufferUse... uses) {
        this.gpu = gpu;
        this.sizeBytes = sizeBytes;
        int usage = BufferUse.flags(uses);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(sizeBytes)
                    .usage(usage)
                    .sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE);
            VmaAllocationCreateInfo allocationInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            if (hostAccess != 0) {
                allocationInfo.flags(hostAccess | Vma.VMA_ALLOCATION_CREATE_MAPPED_BIT)
                        .requiredFlags(VK12.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                | VK12.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            }

            LongBuffer pBuffer = stack.mallocLong(1);
            PointerBuffer pAllocation = stack.mallocPointer(1);
            VmaAllocationInfo result = VmaAllocationInfo.calloc(stack);
            gpu.check(Vma.vmaCreateBuffer(gpu.vma(), bufferInfo, allocationInfo, pBuffer, pAllocation, result),
                    "Failed to allocate buffer " + label);
            this.handle = pBuffer.get(0);
            this.allocation = pAllocation.get(0);
            this.mapped = result.pMappedData();
            this.memoryType = result.memoryType();
            gpu.profiler.allocation(label, this.memoryType, result.size(), this.mapped != 0);
        }

        if (this.mapped != 0) {
            gpu.mappedBuffers.count(this.memoryType, sizeBytes);
        }
        gpu.label(VK12.VK_OBJECT_TYPE_BUFFER, this.handle, "Sunflower " + label);
        this.address = (usage & VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0
                ? gpu.bufferAddress(this.handle)
                : 0;
    }

    public static SunflowerBuffer deviceLocal(Gpu gpu, String label, long sizeBytes,
                                              BufferUse... uses) {
        return new SunflowerBuffer(gpu, label, sizeBytes, 0, uses);
    }

    /** Persistently mapped and coherent: write through {@link #mapped()}, never read back. */
    public static SunflowerBuffer hostVisible(Gpu gpu, String label, long sizeBytes,
                                              BufferUse... uses) {
        return new SunflowerBuffer(
                gpu, label, sizeBytes, Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT, uses);
    }

    /** Persistently mapped, for reading through {@link #mapped()} what the GPU has copied into it. */
    public static SunflowerBuffer hostReadable(Gpu gpu, String label, long sizeBytes,
                                              BufferUse... uses) {
        return new SunflowerBuffer(
                gpu, label, sizeBytes, Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT, uses);
    }

    public ByteBuffer mapped() {
        return MemoryUtil.memByteBuffer(this.mapped, Math.toIntExact(this.sizeBytes));
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        if (this.mapped != 0) {
            this.gpu.mappedBuffers.count(this.memoryType, -this.sizeBytes);
        }
        this.gpu.queueForDestroy(() -> Vma.vmaDestroyBuffer(this.gpu.vma(), this.handle, this.allocation));
    }
}
