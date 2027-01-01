package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;

import java.nio.ByteBuffer;

/** A buffer of {@link GeometryRecord}s, in which a hit looks up {@code instanceCustomIndex + geometryIndex}. */
public final class GeometryRecords implements AutoCloseable {
    /** Of {@code GeometryRecord.origin}. */
    private static final int ORIGIN_OFFSET = 16;

    public final int capacity;
    public final SunflowerBuffer buffer;

    public GeometryRecords(Gpu gpu, int capacity) {
        this.capacity = capacity;
        this.buffer = SunflowerBuffer.hostVisible(
                gpu, "geometry records", (long) capacity * GeometryRecord.SIZE_BYTES, BufferUse.STORAGE);
    }

    public void write(int index, GeometryRecord record) {
        record.write(new Std140Writer(this.buffer.mapped(), index * GeometryRecord.SIZE_BYTES));
    }

    /** Gives so many records another place relative to the camera, and leaves the rest of them as it is. */
    public void move(int first, int count, float x, float y, float z) {
        ByteBuffer records = this.buffer.mapped();
        for (int i = first; i < first + count; i++) {
            int origin = i * GeometryRecord.SIZE_BYTES + ORIGIN_OFFSET;
            records.putFloat(origin, x).putFloat(origin + Float.BYTES, y).putFloat(origin + 2 * Float.BYTES, z);
        }
    }

    @Override
    public void close() {
        this.buffer.close();
    }
}
