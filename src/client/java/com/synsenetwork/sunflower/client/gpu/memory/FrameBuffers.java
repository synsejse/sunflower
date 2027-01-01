package com.synsenetwork.sunflower.client.gpu.memory;

import com.synsenetwork.sunflower.client.gpu.Gpu;

/**
 * A buffer that the CPU writes anew every frame. There is one for each frame in flight, so that none changes while the
 * GPU still reads it.
 */
public final class FrameBuffers implements AutoCloseable {
    private final Gpu gpu;
    private final long sizeBytes;
    private final SunflowerBuffer[] buffers = new SunflowerBuffer[Gpu.FRAMES_IN_FLIGHT];

    public FrameBuffers(Gpu gpu, String label, long sizeBytes, BufferUse... uses) {
        this.gpu = gpu;
        this.sizeBytes = sizeBytes;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = SunflowerBuffer.hostVisible(gpu, label, sizeBytes, uses);
        }
    }

    /** The one for this frame. */
    public SunflowerBuffer get() {
        return this.buffers[this.gpu.frameSlot()];
    }

    /** Fills the one for this frame. */
    public void write(ShaderStruct struct) {
        Std140Writer out = new Std140Writer(this.get().mapped());
        struct.write(out);
        out.checkSize(struct, this.sizeBytes);
    }

    @Override
    public void close() {
        for (SunflowerBuffer buffer : this.buffers) {
            buffer.close();
        }
    }
}
