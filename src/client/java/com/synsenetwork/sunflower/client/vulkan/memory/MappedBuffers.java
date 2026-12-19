package com.synsenetwork.sunflower.client.vulkan.memory;

import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

/**
 * Counts the bytes of the buffers that the CPU writes or reads, by where VMA has put each of them. Drivers that let
 * the CPU reach video memory get most of them there, and the others keep them in system memory. Render thread only.
 */
public final class MappedBuffers {
    /** @param videoBytes those on a heap of the GPU, which count towards its video memory */
    public record Stats(long videoBytes, long systemBytes) {
        public long totalBytes() {
            return this.videoBytes + this.systemBytes;
        }
    }

    private final boolean[] deviceLocalTypes;
    private long videoBytes;
    private long systemBytes;

    public MappedBuffers(VkPhysicalDeviceMemoryProperties memoryProperties) {
        this.deviceLocalTypes = new boolean[memoryProperties.memoryTypeCount()];
        for (int i = 0; i < this.deviceLocalTypes.length; i++) {
            int heap = memoryProperties.memoryTypes(i).heapIndex();
            this.deviceLocalTypes[i] =
                    (memoryProperties.memoryHeaps(heap).flags() & VK12.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0;
        }
    }

    /** @param bytes negative for a buffer that is closed */
    void count(int memoryType, long bytes) {
        if (this.deviceLocalTypes[memoryType]) {
            this.videoBytes += bytes;
        } else {
            this.systemBytes += bytes;
        }
    }

    public Stats stats() {
        return new Stats(this.videoBytes, this.systemBytes);
    }
}
