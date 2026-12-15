package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;

/** The indices 0, 1, 2, 2, 3, 0 of vanilla's quads, shared by every BLAS build. terrain.slang mirrors the order. */
final class QuadIndexBuffer implements AutoCloseable {
    private static final int BYTES_PER_QUAD = 6 * Integer.BYTES;
    private static final int MIN_QUADS = 1 << 14;

    private final VkContext ctx;
    private VkBufferAlloc buffer;

    QuadIndexBuffer(VkContext ctx) {
        this.ctx = ctx;
    }

    /** Address of at least this many quads' indices, valid for builds recorded this frame. */
    long address(int quads) {
        if (this.buffer == null || this.buffer.size < (long) quads * BYTES_PER_QUAD) {
            this.close();
            this.buffer = this.create(Math.max(MIN_QUADS, Integer.highestOneBit(quads) * 2));
        }
        return this.buffer.address;
    }

    private VkBufferAlloc create(int quads) {
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        VkBufferAlloc created =
                VkBufferAlloc.hostVisible(this.ctx, "quad indices", (long) quads * BYTES_PER_QUAD, usage);
        ByteBuffer indices = created.mapped();
        for (int vertex = 0; vertex < quads * 4; vertex += 4) {
            indices.putInt(vertex).putInt(vertex + 1).putInt(vertex + 2);
            indices.putInt(vertex + 2).putInt(vertex + 3).putInt(vertex);
        }
        return created;
    }

    @Override
    public void close() {
        if (this.buffer != null) {
            this.buffer.close();
            this.buffer = null;
        }
    }
}
