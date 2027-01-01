package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.Map;

import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTICES_PER_QUAD;

/**
 * The indices 0, 1, 2, 2, 3, 0 of vanilla's quads, shared by the builds of all layers but those with a
 * {@link GreedyMesh}: one buffer for each {@link Format}, made when a layer first needs it. terrain.slang mirrors the
 * order.
 */
public final class QuadIndexBuffer implements AutoCloseable {
    private static final int INDICES_PER_QUAD = 6;
    private static final int SHORT_QUADS = (1 << Short.SIZE) / VERTICES_PER_QUAD;

    /** Chosen by the number of source quads. Joining faces can still leave the last vertex in use. */
    enum Format {
        SHORT(BlasBatch.Indices.SHORT, Short.BYTES),
        INT(BlasBatch.Indices.INT, Integer.BYTES);

        final BlasBatch.Indices indices;
        final int quadBytes;

        Format(BlasBatch.Indices indices, int indexBytes) {
            this.indices = indices;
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

    private final Gpu gpu;
    private final Map<Format, SunflowerBuffer> buffers = new EnumMap<>(Format.class);

    QuadIndexBuffer(Gpu gpu) {
        this.gpu = gpu;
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
        SunflowerBuffer created = SunflowerBuffer.hostVisible(
                this.gpu, "quad indices", (long) quadCount * format.quadBytes,
                BufferUse.ADDRESS, BufferUse.BUILD_INPUT);

        ByteBuffer indices = created.mapped();
        for (int vertex = 0; vertex < quadCount * VERTICES_PER_QUAD; vertex += VERTICES_PER_QUAD) {
            format.write(indices, vertex, vertex + 1, vertex + 2, vertex + 3);
        }

        return created;
    }

    @Override
    public void close() {
        this.buffers.values().forEach(SunflowerBuffer::close);
        this.buffers.clear();
    }
}
