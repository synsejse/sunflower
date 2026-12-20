package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The section dispatcher's staging buffer. Workers append under its upload lock, directly into mapped memory.
 * Vanilla decides when each slice is installed or cancelled. At the end of the upload, before releasing the lock,
 * the render thread records the copies to the terrain heaps. Only then can another frame use the installed meshes.
 */
final class TerrainStaging extends StagingBuffer {
    private static final int PAGE_BYTES = 32 << 20;
    private static final int MAX_PAGES = SunflowerVulkanContext.FRAMES_IN_FLIGHT + 1;
    /** Keep even a large load within the render thread's memory stack. */
    private static final int COPIES_PER_COMMAND = 256;

    /** Only the render thread acquires a page or marks it reusable after submission. */
    private static final class Page implements AutoCloseable {
        private final SunflowerBuffer buffer;
        private final ByteBuffer mapped;
        private boolean busy;

        private Page(SunflowerVulkanContext ctx, int sizeBytes) {
            this.buffer = SunflowerBuffer.hostVisible(ctx, "terrain staging", sizeBytes,
                    VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            this.mapped = this.buffer.mapped();
        }

        @Override
        public void close() {
            this.buffer.close();
        }
    }

    private record Copy(long source, long target, long size) {
    }

    private final SunflowerVulkanContext ctx;
    /** Vanilla's size of its staging buffer, which also bounds a single layer. */
    private final int maximumBytes;
    /** The pool of pages of {@link #PAGE_BYTES}. A page outside of it is closed once it has been copied from. */
    private final List<Page> pages = new ArrayList<>();
    /** The copies of this upload that are not recorded yet, by terrain heap and by offset within it. */
    private final Map<GpuBuffer, TreeMap<Long, Copy>> copies = new IdentityHashMap<>();
    /** What workers append to, and what the copies read from. */
    private Page page;
    /** Whether {@link #page} holds anything since it was taken. Written under the upload lock. */
    private boolean hasData;
    /** Whether a layer waits for a page of {@link #maximumBytes}, which the next rotation takes. Under the lock too. */
    private boolean needsLargePage;

    TerrainStaging(SunflowerVulkanContext ctx, int maximumBytes) {
        this.ctx = ctx;
        this.maximumBytes = maximumBytes;
        this.page = this.acquire();
    }

    private Page acquire() {
        if (this.needsLargePage) {
            this.needsLargePage = false;
            return new Page(this.ctx, this.maximumBytes);
        }

        for (Page available : this.pages) {
            if (!available.busy) {
                return available;
            }
        }

        Page next = new Page(this.ctx, Math.min(PAGE_BYTES, this.maximumBytes));
        if (this.pages.size() < MAX_PAGES) {
            this.pages.add(next);
        }
        return next;
    }

    /** Any thread under the upload lock. Leave space for a vertex and index slice to succeed together on retry. */
    @Override
    public @Nullable BufferHandle tryAppend(ByteBuffer buffer) {
        if (this.page.mapped.capacity() < this.maximumBytes && buffer.remaining() > PAGE_BYTES / 2) {
            this.needsLargePage = true;
        }
        if (this.needsLargePage) {
            return null;
        }

        BufferHandle handle = super.tryAppend(buffer);
        this.hasData |= handle != null;
        return handle;
    }

    @Override
    protected ByteBuffer getWriteBuffer() {
        return this.page.mapped;
    }

    @Override
    public Uploader startUploading(CommandEncoder encoder) {
        // A large layer can be the first request. With no handles vanilla never calls rotateBuffer.
        if (this.needsLargePage && !this.hasData) {
            if (!this.pages.contains(this.page)) {
                this.page.close();
            }
            this.page = this.acquire();
        }

        return new Uploader(encoder) {
            @Override
            public void close() {
                TerrainStaging.this.flush();
                super.close();
            }
        };
    }

    @Override
    protected void rotateBuffer() {
        Page used = this.page;
        if (this.pages.contains(used)) {
            used.busy = true;
            this.ctx.queueForDestroy(() -> used.busy = false);
        } else {
            // An unusually large layer or several uploads in one submission can exceed the normal pool.
            used.close();
        }
        this.hasData = false;
        this.page = this.acquire();
    }

    @Override
    protected void copyTo(CommandEncoder encoder, GpuBuffer destination, long target, long source, long size) {
        TreeMap<Long, Copy> regions = this.copies.computeIfAbsent(destination, key -> new TreeMap<>());
        // An installation callback can free an old slice. A later allocation can reuse it in this same upload.
        Map.Entry<Long, Copy> previous = regions.lowerEntry(target + size);
        if (previous != null && previous.getKey() + previous.getValue().size > target) {
            this.flush();
            regions = this.copies.computeIfAbsent(destination, key -> new TreeMap<>());
        }
        regions.put(target, new Copy(source, target, size));
    }

    private void flush() {
        if (this.copies.isEmpty()) {
            return;
        }

        this.ctx.runTransient(this::record);
        this.copies.clear();
    }

    private void record(VkCommandBuffer cb) {
        // Vanilla may just have drawn from a slice we are replacing. runTransient orders the next use after us.
        this.ctx.barriers.full(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer regions = VkBufferCopy.malloc(COPIES_PER_COMMAND, stack);
            for (Map.Entry<GpuBuffer, TreeMap<Long, Copy>> entry : this.copies.entrySet()) {
                long destination = ((VulkanGpuBuffer) entry.getKey()).vkBuffer();
                regions.clear();
                for (Copy copy : entry.getValue().values()) {
                    regions.get().srcOffset(copy.source).dstOffset(copy.target).size(copy.size);
                    if (!regions.hasRemaining()) {
                        VK12.vkCmdCopyBuffer(cb, this.page.buffer.handle, destination, regions.flip());
                        regions.clear();
                    }
                }
                if (regions.position() != 0) {
                    VK12.vkCmdCopyBuffer(cb, this.page.buffer.handle, destination, regions.flip());
                }
            }
        }
    }

    @Override
    public void close() {
        if (!this.pages.contains(this.page)) {
            this.page.close();
        }
        this.pages.forEach(Page::close);
        this.copies.clear();
    }
}
