package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;

/**
 * The indices 0, 1, 2, 2, 3, 0 of vanilla's quads, shared by the builds of all layers but those with a
 * {@link GreedyMesh}. terrain.slang mirrors the order.
 */
public final class QuadIndexBuffer implements AutoCloseable {
    private static final int VERTICES_PER_QUAD = 4;
    static final int BYTES_PER_QUAD = 6 * Integer.BYTES;
    private static final int MIN_QUADS = 1 << 14;

    private final SunflowerVulkanContext ctx;
    private SunflowerBuffer buffer;

    QuadIndexBuffer(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    /** Returns a device address covering at least {@code quadCount} quads, valid for builds recorded this frame. */
    long address(int quadCount) {
        long neededBytes = (long) quadCount * BYTES_PER_QUAD;
        if (this.buffer == null || this.buffer.sizeBytes < neededBytes) {
            this.close();
            this.buffer = this.create(Math.max(MIN_QUADS, Integer.highestOneBit(quadCount) * 2));
        }

        return this.buffer.address;
    }

    private SunflowerBuffer create(int quadCount) {
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        SunflowerBuffer created = SunflowerBuffer.hostVisible(
                this.ctx, "quad indices", (long) quadCount * BYTES_PER_QUAD, usage);

        ByteBuffer indices = created.mapped();
        for (int vertex = 0; vertex < quadCount * VERTICES_PER_QUAD; vertex += VERTICES_PER_QUAD) {
            indices.putInt(vertex).putInt(vertex + 1).putInt(vertex + 2);
            indices.putInt(vertex + 2).putInt(vertex + 3).putInt(vertex);
        }

        return created;
    }

    long sizeBytes() {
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
