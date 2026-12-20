package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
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
 */
public final class SectionUpload implements AutoCloseable {
    /** Enough for the sections of most frames. A larger slice gets a page of its own. */
    private static final int PAGE_BYTES = 256 * 1024;
    private static final int USAGE = VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
            | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

    private final SunflowerVulkanContext ctx;
    private final VkCommandBuffer cb;
    /** The page with room left, {@code null} before the first slice. Full ones are closed already. */
    private @Nullable SunflowerBuffer page;
    private int usedBytes;

    public SectionUpload(SunflowerVulkanContext ctx, VkCommandBuffer cb) {
        this.ctx = ctx;
        this.cb = cb;
    }

    /** Where a slice of so many bytes begins in {@link #page}. Both index widths take whole words per quad. */
    private int reserve(int sizeBytes) {
        if (this.page == null || this.page.sizeBytes - this.usedBytes < sizeBytes) {
            this.close();
            this.page = SunflowerBuffer.hostVisible(this.ctx, "section upload", Math.max(PAGE_BYTES, sizeBytes), USAGE);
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
    ByteBuffer copyTo(SunflowerBuffer destination) {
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

    @Override
    public void close() {
        if (this.page != null) {
            this.page.close();
            this.page = null;
        }
    }
}
