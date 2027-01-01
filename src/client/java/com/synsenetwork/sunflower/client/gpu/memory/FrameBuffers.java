package com.synsenetwork.sunflower.client.gpu.memory;

import com.synsenetwork.sunflower.client.gpu.Gpu;

/**
 * A buffer that the CPU writes anew every frame. There is one for each frame in flight, so that none changes while the
 * GPU still reads it.
 */
public final class FrameBuffers implements AutoCloseable {
    private final Gpu gpu;
    private final SunflowerBuffer[] buffers = new SunflowerBuffer[Gpu.FRAMES_IN_FLIGHT];

    /** @param usage {@code VkBufferUsageFlags} */
    public FrameBuffers(Gpu gpu, String label, long sizeBytes, int usage) {
        this.gpu = gpu;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = SunflowerBuffer.hostVisible(gpu, label, sizeBytes, usage);
        }
    }

    /** The one for this frame. */
    public SunflowerBuffer get() {
        return this.buffers[this.gpu.frameSlot()];
    }

    @Override
    public void close() {
        for (SunflowerBuffer buffer : this.buffers) {
            buffer.close();
        }
    }
}
