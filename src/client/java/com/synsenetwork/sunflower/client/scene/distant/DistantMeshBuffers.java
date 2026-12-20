package com.synsenetwork.sunflower.client.scene.distant;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Heap buffers for the meshes of one world. Any thread takes a buffer of the next power of two and owns it
 * until the render thread copies its contents. Abandoned jobs can simply let their buffers go.
 */
final class DistantMeshBuffers {
    private static final int MAX_BUFFER_BYTES = 8 * 1024 * 1024;
    private static final int MAX_POOLED_BYTES = 32 * 1024 * 1024;
    private final List<ArrayDeque<ByteBuffer>> sizes = new ArrayList<>();
    private int pooledBytes;

    DistantMeshBuffers() {
        for (int size = 1; size <= MAX_BUFFER_BYTES; size *= 2) {
            this.sizes.add(new ArrayDeque<>());
        }
    }

    ByteBuffer take(int bytes) {
        if (bytes > MAX_BUFFER_BYTES) {
            return ByteBuffer.allocate(bytes).order(ByteOrder.nativeOrder());
        }

        int index = Integer.SIZE - Integer.numberOfLeadingZeros(bytes - 1);
        synchronized (this) {
            ByteBuffer buffer = this.sizes.get(index).pollLast();
            if (buffer != null) {
                this.pooledBytes -= buffer.capacity();
                return buffer.clear().limit(bytes);
            }
        }
        return ByteBuffer.allocate(1 << index).order(ByteOrder.nativeOrder()).limit(bytes);
    }

    synchronized void release(ByteBuffer buffer) {
        int capacity = buffer.capacity();
        if (capacity > MAX_BUFFER_BYTES || this.pooledBytes + capacity > MAX_POOLED_BYTES) {
            return;
        }

        this.sizes.get(Integer.numberOfTrailingZeros(capacity)).addLast(buffer);
        this.pooledBytes += capacity;
    }
}
