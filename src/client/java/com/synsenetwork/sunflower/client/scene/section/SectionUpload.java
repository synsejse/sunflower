package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/**
 * What the sections that one frame builds send to the GPU: the contents of their material buffers, which it records
 * the copies of, and the indices of their joined faces, which the builds read in place. All of it shares pages of
 * host-visible memory, which stay until the frame's commands have run. Distant meshes share those pages for their
 * vertices, materials, face maps and build indices. Each batch orders its copies before its builds.
 * The light grid uses the same pages and sceneToTracing orders its copy. Each frame in flight reuses its own pages.
 */
public final class SectionUpload implements AutoCloseable {
    /** Enough for the sections of most frames. A larger slice gets a page of its own. */
    private static final int PAGE_BYTES = 256 * 1024;
    private static final int USAGE = VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
            | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

    /** Keep two ordinary pages per frame slot. A burst of terrain builds must not set the idle memory cost. */
    private static final int CACHED_PAGES = 2;
    private static final int BUILD_FLAGS =
            KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                    | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR;

    private final SunflowerVulkanContext ctx;
    /** Sections and distant meshes record separate batches with the same scratch, ordered by buildToBuild. */
    public final BlasBatch batch;
    private final SunflowerBuffer[][] pages =
            new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT][CACHED_PAGES];
    private VkCommandBuffer cb;
    private int frame;
    private int nextPage;
    private @Nullable SunflowerBuffer page;
    private @Nullable SunflowerBuffer overflow;
    private int usedBytes;

    public SectionUpload(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.batch = new BlasBatch(ctx, BUILD_FLAGS, SectionGeometry.VERTEX_BYTES);
    }

    /** Vanilla has finished reading this frame slot's previous pages. */
    public void beginFrame(VkCommandBuffer cb, int frame) {
        this.batch.clear();
        this.cb = cb;
        this.frame = frame;
        this.nextPage = 0;
        this.page = null;
    }

    /** Where a slice of so many bytes begins in {@link #page}. Both index widths take whole words per quad. */
    private int reserve(int sizeBytes) {
        if (this.page == null || this.page.sizeBytes - this.usedBytes < sizeBytes) {
            if (this.overflow != null) {
                this.overflow.close();
                this.overflow = null;
            }
            if (sizeBytes <= PAGE_BYTES && this.nextPage < CACHED_PAGES) {
                SunflowerBuffer[] slot = this.pages[this.frame];
                if (slot[this.nextPage] == null) {
                    slot[this.nextPage] = SunflowerBuffer.hostVisible(this.ctx, "section upload", PAGE_BYTES, USAGE);
                }
                this.page = slot[this.nextPage++];
            } else {
                this.page = SunflowerBuffer.hostVisible(
                        this.ctx, "section upload", Math.max(PAGE_BYTES, sizeBytes), USAGE);
                this.overflow = this.page;
            }
            this.usedBytes = 0;
        }

        int offset = this.usedBytes;
        this.usedBytes += sizeBytes;
        return offset;
    }

    /** Writes the indices that the build of a layer with joined faces reads, and returns their address. */
    long indices(GreedyMesh mesh) {
        int offset = this.reserve(mesh.indexBytes());
        mesh.writeIndices(this.page.mapped().position(offset));
        return this.page.address + offset;
    }

    /** Records the copy of a slice into all of a buffer. The caller fills the slice, which is as large. */
    public ByteBuffer copyTo(SunflowerBuffer destination) {
        int sizeBytes = Math.toIntExact(destination.sizeBytes);
        int offset = this.reserve(sizeBytes);
        this.copy(destination, offset);
        ByteBuffer mapped = this.page.mapped();
        return mapped.slice(offset, sizeBytes).order(mapped.order());
    }

    /**
     * Copies a distant mesh into a slice, then only its permanent data to the device. Returns the address of the
     * trailing indices for the build, unused if all faces have their own triangles.
     */
    public long copyWithIndices(SunflowerBuffer destination, ByteBuffer[] contents, @Nullable GreedyMesh greedy,
                                ByteBuffer[] indices) {
        int sizeBytes = Math.toIntExact(destination.sizeBytes);
        int offset = this.reserve(sizeBytes + (greedy == null ? 0 : greedy.indexBytes()));
        ByteBuffer out = this.page.mapped().position(offset);
        for (ByteBuffer part : contents) {
            out.put(part.rewind());
        }
        if (greedy != null) {
            greedy.write(out);
            out.position(offset + sizeBytes);
            for (ByteBuffer part : indices) {
                out.put(part.rewind());
            }
        }
        this.copy(destination, offset);
        return this.page.address + offset + destination.sizeBytes;
    }

    private void copy(SunflowerBuffer destination, int offset) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack).srcOffset(offset).size(destination.sizeBytes);
            VK12.vkCmdCopyBuffer(this.cb, this.page.handle, destination.handle, region);
        }
    }

    /** The last temporary page can retire once all the copies have been recorded. */
    public void endFrame() {
        if (this.overflow != null) {
            this.overflow.close();
            this.overflow = null;
        }
        this.page = null;
    }

    @Override
    public void close() {
        this.endFrame();
        this.batch.close();
        for (SunflowerBuffer[] slot : this.pages) {
            for (int i = 0; i < slot.length; i++) {
                if (slot[i] != null) {
                    slot[i].close();
                    slot[i] = null;
                }
            }
        }
    }
}
