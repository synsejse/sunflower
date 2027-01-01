package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;

/**
 * Heap pages for the meshes of one world. Any thread takes pages and owns them until the render thread copies
 * their contents. Abandoned jobs can simply let their pages go. Whole pages return to a pool, so a change of tile or
 * layer doesn't strand the space of the previous mesh. The last page of a mesh has its exact size.
 */
final class DistantMeshBuffers {
    /** Whole quads of vertices and of either width of indices must fit without crossing a page boundary. */
    private static final int QUADS_PER_PAGE = 1536;
    static final int PAGE_BYTES = QUADS_PER_PAGE * SectionGeometry.QUAD_BYTES;
    private static final int POOLED_PAGES = 24 * 1024 * 1024 / PAGE_BYTES;
    private static final ByteBuffer[] EMPTY = new ByteBuffer[0];

    private final ArrayDeque<ByteBuffer> pool = new ArrayDeque<>();

    ByteBuffer[] take(int bytes) {
        if (bytes == 0) {
            return EMPTY;
        }

        ByteBuffer[] pages = new ByteBuffer[Math.ceilDiv(bytes, PAGE_BYTES)];
        for (int i = 0; i < pages.length; i++) {
            int length = Math.min(bytes, PAGE_BYTES);
            ByteBuffer page = null;
            if (length == PAGE_BYTES) {
                synchronized (this) {
                    page = this.pool.pollLast();
                }
            }

            pages[i] = page != null ? page.clear() : ByteBuffer.allocate(length).order(ByteOrder.nativeOrder());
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
            if (page.capacity() == PAGE_BYTES && this.pool.size() < POOLED_PAGES) {
                this.pool.addLast(page);
            }
        }
    }
}
