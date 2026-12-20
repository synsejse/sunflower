package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.Map;

/**
 * The indices 0, 1, 2, 2, 3, 0 of vanilla's quads, shared by the builds of all layers but those with a
 * {@link GreedyMesh}: one buffer for each {@link Format}, made when a layer first needs it. terrain.slang mirrors the
 * order.
 */
public final class QuadIndexBuffer implements AutoCloseable {
    private static final int VERTICES_PER_QUAD = 4;
    private static final int INDICES_PER_QUAD = 6;
    private static final int SHORT_QUADS = (1 << Short.SIZE) / VERTICES_PER_QUAD;

    /** Chosen by the number of source quads. Joining faces can still leave the last vertex in use. */
    enum Format {
        SHORT(VK12.VK_INDEX_TYPE_UINT16, Short.BYTES),
        INT(VK12.VK_INDEX_TYPE_UINT32, Integer.BYTES);

        final int indexType;
        final int quadBytes;

        Format(int indexType, int indexBytes) {
            this.indexType = indexType;
            this.quadBytes = INDICES_PER_QUAD * indexBytes;
        }

        static Format forQuads(int count) {
            return count <= SHORT_QUADS ? SHORT : INT;
        }

        void write(ByteBuffer out, int a, int b, int c, int d) {
            if (this == SHORT) {
                out.putShort((short) a).putShort((short) b).putShort((short) c);
                out.putShort((short) c).putShort((short) d).putShort((short) a);
            } else {
                out.putInt(a).putInt(b).putInt(c);
                out.putInt(c).putInt(d).putInt(a);
            }
        }
    }

    private final SunflowerVulkanContext ctx;
    private final Map<Format, SunflowerBuffer> buffers = new EnumMap<>(Format.class);

    QuadIndexBuffer(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    /** Returns a device address covering at least {@code quadCount} quads, valid for builds recorded this frame. */
    long address(Format format, int quadCount) {
        SunflowerBuffer buffer = this.buffers.get(format);
        if (buffer == null || buffer.sizeBytes < (long) quadCount * format.quadBytes) {
            if (buffer != null) {
                buffer.close();
            }
            int capacity = format == Format.SHORT ? SHORT_QUADS : Integer.highestOneBit(quadCount) * 2;
            buffer = this.create(format, capacity);
            this.buffers.put(format, buffer);
        }
        return buffer.address;
    }

    private SunflowerBuffer create(Format format, int quadCount) {
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        SunflowerBuffer created = SunflowerBuffer.hostVisible(
                this.ctx, "quad indices", (long) quadCount * format.quadBytes, usage);

        ByteBuffer indices = created.mapped();
        for (int vertex = 0; vertex < quadCount * VERTICES_PER_QUAD; vertex += VERTICES_PER_QUAD) {
            format.write(indices, vertex, vertex + 1, vertex + 2, vertex + 3);
        }

        return created;
    }

    long sizeBytes() {
        return this.buffers.values().stream().mapToLong(buffer -> buffer.sizeBytes).sum();
    }

    @Override
    public void close() {
        this.buffers.values().forEach(SunflowerBuffer::close);
        this.buffers.clear();
    }
}
