package com.synsenetwork.sunflower.client.scene.distant;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Heap pages for the meshes of one world. Any thread takes pages and owns them until the render thread copies
 * their contents. Abandoned jobs can simply let their pages go. Large meshes share one page size so a change
 * of tile or layer doesn't strand the space of the previous mesh.
 */
final class DistantMeshBuffers {
    /** Whole quads of vertices and of either width of indices must fit without crossing a page boundary. */
    private static final int QUADS_PER_PAGE = 1536;
    static final int PAGE_BYTES = QUADS_PER_PAGE * DistantGeometry.QUAD_BYTES;
    /** Reserve most of the pool for full pages, regardless of how many small sections have been uploaded. */
    private static final int FULL_PAGE_LIMIT = 24 * 1024 * 1024 / PAGE_BYTES;
    private static final int SMALL_PAGE_BYTES = 8 * 1024 * 1024;
    private static final ByteBuffer[] EMPTY = new ByteBuffer[0];

    private final List<ArrayDeque<ByteBuffer>> sizes = new ArrayList<>();
    private final ArrayDeque<ByteBuffer> full = new ArrayDeque<>();
    private int smallBytes;

    DistantMeshBuffers() {
        for (int size = 1; size < PAGE_BYTES; size *= 2) {
            this.sizes.add(new ArrayDeque<>());
        }
    }

    /** The last page ends at its exact byte count even when its backing array is larger. */
    ByteBuffer[] take(int bytes) {
        if (bytes == 0) {
            return EMPTY;
        }

        ByteBuffer[] pages = new ByteBuffer[Math.ceilDiv(bytes, PAGE_BYTES)];
        for (int i = 0; i < pages.length; i++) {
            int length = Math.min(bytes, PAGE_BYTES);
            int index = Integer.SIZE - Integer.numberOfLeadingZeros(length - 1);
            boolean large = index == this.sizes.size();
            ByteBuffer page;
            synchronized (this) {
                page = large ? this.full.pollLast() : this.sizes.get(index).pollLast();
                if (page != null && !large) {
                    this.smallBytes -= page.capacity();
                }
            }

            if (page == null) {
                page = ByteBuffer.allocate(large ? PAGE_BYTES : 1 << index).order(ByteOrder.nativeOrder());
            }
            pages[i] = page.clear().limit(length);
            bytes -= length;
        }
        return pages;
    }

    synchronized void release(DistantGeometry geometry) {
        this.recycle(geometry.pages());
        this.recycle(geometry.indices());
    }

    private void recycle(ByteBuffer[] pages) {
        for (ByteBuffer page : pages) {
            int capacity = page.capacity();
            if (capacity == PAGE_BYTES) {
                if (this.full.size() < FULL_PAGE_LIMIT) {
                    this.full.addLast(page);
                }
            } else if (this.smallBytes + capacity <= SMALL_PAGE_BYTES) {
                this.sizes.get(Integer.numberOfTrailingZeros(capacity)).addLast(page);
                this.smallBytes += capacity;
            }
        }
    }
}
