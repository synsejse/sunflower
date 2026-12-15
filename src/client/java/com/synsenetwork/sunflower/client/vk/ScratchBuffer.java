package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.vulkan.VK12;

/** Growing scratch memory for acceleration structure builds. Barriers separate the builds that share it. */
public final class ScratchBuffer implements AutoCloseable {
    private final VkContext ctx;
    private VkBufferAlloc buffer;

    public ScratchBuffer(VkContext ctx) {
        this.ctx = ctx;
    }

    /** Returns an aligned device address with at least {@code sizeBytes} behind it. */
    public long address(long sizeBytes) {
        long neededBytes = sizeBytes + this.ctx.scratchAlignment();
        if (this.buffer == null || this.buffer.sizeBytes < neededBytes) {
            this.close();
            this.buffer = VkBufferAlloc.deviceLocal(this.ctx, "build scratch", neededBytes + neededBytes / 2,
                    VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
        }

        return this.ctx.alignScratch(this.buffer.address);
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
