package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.vulkan.VK12;

/** Growing scratch memory for acceleration structure builds. Barriers separate the builds that share it. */
public final class ScratchBuffer implements AutoCloseable {
    private final VkContext ctx;
    private VkBufferAlloc buffer;

    public ScratchBuffer(VkContext ctx) {
        this.ctx = ctx;
    }

    /** An aligned address with at least {@code size} bytes behind it. */
    public long address(long size) {
        long needed = size + this.ctx.scratchAlignment();
        if (this.buffer == null || this.buffer.size < needed) {
            this.close();
            this.buffer = VkBufferAlloc.deviceLocal(this.ctx, "build scratch", needed + needed / 2,
                    VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
        }
        return VkContext.alignUp(this.buffer.address, this.ctx.scratchAlignment());
    }

    @Override
    public void close() {
        if (this.buffer != null) {
            this.buffer.close();
            this.buffer = null;
        }
    }
}
