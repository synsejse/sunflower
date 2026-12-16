package com.synsenetwork.sunflower.client.vulkan.memory;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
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
    private final SunflowerVulkanContext ctx;
    private final long allocation;
    private final long mapped;
    public final long handle;
    public final long sizeBytes;
    /** Unsigned 64-bit device address, or 0 without {@code SHADER_DEVICE_ADDRESS} usage. */
    public final long address;
    private boolean closed;

    private SunflowerBuffer(SunflowerVulkanContext ctx, String label, long sizeBytes, int usage, boolean hostVisible) {
        this.ctx = ctx;
        this.sizeBytes = sizeBytes;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(sizeBytes)
                    .usage(usage)
                    .sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE);
            var allocationInfo = VmaAllocationCreateInfo.calloc(stack).usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            if (hostVisible) {
                allocationInfo.flags(Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT
                                | Vma.VMA_ALLOCATION_CREATE_MAPPED_BIT)
                        .requiredFlags(VK12.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                | VK12.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            }

            LongBuffer pBuffer = stack.mallocLong(1);
            PointerBuffer pAllocation = stack.mallocPointer(1);
            var result = VmaAllocationInfo.calloc(stack);
            ctx.check(Vma.vmaCreateBuffer(ctx.vma(), bufferInfo, allocationInfo, pBuffer, pAllocation, result),
                    "Failed to allocate buffer " + label);
            this.handle = pBuffer.get(0);
            this.allocation = pAllocation.get(0);
            this.mapped = result.pMappedData();
        }

        ctx.label(VK12.VK_OBJECT_TYPE_BUFFER, this.handle, "Sunflower " + label);
        this.address = (usage & VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0
                ? ctx.bufferAddress(this.handle)
                : 0;
    }

    public static SunflowerBuffer deviceLocal(SunflowerVulkanContext ctx, String label, long sizeBytes, int usage) {
        return new SunflowerBuffer(ctx, label, sizeBytes, usage, false);
    }

    /** Persistently mapped and coherent: write through {@link #mapped()}, never read back. */
    public static SunflowerBuffer hostVisible(SunflowerVulkanContext ctx, String label, long sizeBytes, int usage) {
        return new SunflowerBuffer(ctx, label, sizeBytes, usage, true);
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
        this.ctx.queueForDestroy(() -> Vma.vmaDestroyBuffer(this.ctx.vma(), this.handle, this.allocation));
    }
}
