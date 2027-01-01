package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.data.GreedyMesh;
import com.synsenetwork.sunflower.client.data.QuadIndices;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.Map;

import static com.synsenetwork.sunflower.client.data.QuadIndices.VERTICES_PER_QUAD;

/**
 * The {@link QuadIndices} of vanilla's quads, shared by the builds of all layers but those with a {@link GreedyMesh}.
 * There is one buffer for each width, made when a layer first needs it.
 */
public final class QuadIndexBuffer implements AutoCloseable {
    private final Gpu gpu;
    private final Map<QuadIndices, SunflowerBuffer> buffers = new EnumMap<>(QuadIndices.class);

    QuadIndexBuffer(Gpu gpu) {
        this.gpu = gpu;
    }

    /** Returns a device address covering at least {@code quadCount} quads, valid for builds recorded this frame. */
    long address(QuadIndices format, int quadCount) {
        SunflowerBuffer buffer = this.buffers.get(format);
        if (buffer == null || buffer.sizeBytes < (long) quadCount * format.quadBytes) {
            if (buffer != null) {
                buffer.close();
            }
            int capacity = format == QuadIndices.SHORT ? QuadIndices.SHORT_QUADS : Integer.highestOneBit(quadCount) * 2;
            buffer = this.create(format, capacity);
            this.buffers.put(format, buffer);
        }
        return buffer.address;
    }

    private SunflowerBuffer create(QuadIndices format, int quadCount) {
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
