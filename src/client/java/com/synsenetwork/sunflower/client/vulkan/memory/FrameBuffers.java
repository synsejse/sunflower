package com.synsenetwork.sunflower.client.vulkan.memory;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;

/**
 * A buffer that the CPU writes anew every frame. There is one for each frame in flight, so that none changes while the
 * GPU still reads it.
 */
public final class FrameBuffers implements AutoCloseable {
    private final SunflowerBuffer[] buffers = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];

    /** @param usage {@code VkBufferUsageFlags} */
    public FrameBuffers(SunflowerVulkanContext ctx, String label, long sizeBytes, int usage) {
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = SunflowerBuffer.hostVisible(ctx, label, sizeBytes, usage);
        }
    }

    /** @param frame which of the frames in flight */
    public SunflowerBuffer get(int frame) {
        return this.buffers[frame];
    }

    @Override
    public void close() {
        for (SunflowerBuffer buffer : this.buffers) {
            buffer.close();
        }
    }
}
