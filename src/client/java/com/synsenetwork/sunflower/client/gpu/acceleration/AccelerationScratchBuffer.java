package com.synsenetwork.sunflower.client.gpu.acceleration;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import org.lwjgl.vulkan.VK12;

/** Growing scratch memory for acceleration structure builds. Barriers separate the builds that share it. */
public final class AccelerationScratchBuffer implements AutoCloseable {
    private final Gpu gpu;
    private SunflowerBuffer buffer;

    public AccelerationScratchBuffer(Gpu gpu) {
        this.gpu = gpu;
    }

    /** Returns an aligned device address with at least {@code sizeBytes} behind it. */
    public long address(long sizeBytes) {
        long neededBytes = sizeBytes + this.gpu.scratchAlignment();
        if (this.buffer == null || this.buffer.sizeBytes < neededBytes) {
            this.close();
            this.buffer = SunflowerBuffer.deviceLocal(this.gpu, "build scratch", neededBytes + neededBytes / 2,
                    VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
        }

        return this.gpu.alignScratch(this.buffer.address);
    }

    public long sizeBytes() {
        return this.buffer != null ? this.buffer.sizeBytes : 0;
    }

    @Override
    public void close() {
        if (this.buffer == null) {
            return;
        }

        this.buffer.close();
        this.buffer = null;
    }
}
