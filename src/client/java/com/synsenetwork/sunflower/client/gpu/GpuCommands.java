package com.synsenetwork.sunflower.client.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageSubresourceRange;

import java.util.Collection;

/**
 * Commands of ours, which the GPU takes up in the order of recording. It overlaps those that none of the
 * {@link #barriers} keeps apart.
 */
public final class GpuCommands {
    /** Keeps even a large load within the render thread's memory stack. */
    private static final int REGIONS_PER_COPY = 256;

    /** A piece of one buffer that goes into another one. */
    public record Region(long source, long target, long sizeBytes) {
    }

    /** For this package, and for the libraries of AMD and NVIDIA, which record into it by themselves. */
    public final VkCommandBuffer buffer;
    public final Barriers barriers;
    private final Gpu gpu;

    /** For a command buffer that somebody else begins and ends. {@link Gpu#record} has one of its own. */
    public GpuCommands(Gpu gpu, VkCommandBuffer buffer) {
        this.gpu = gpu;
        this.buffer = buffer;
        this.barriers = new Barriers(buffer);
    }

    /** See {@link GpuProfiler#mark}. */
    public void mark(GpuProfiler.Section section, String name) {
        this.gpu.profiler.mark(this, section, name);
    }

    /** Fills all of {@code target} with what begins at {@code offset}. */
    public void copy(SunflowerBuffer source, long offset, SunflowerBuffer target) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack).srcOffset(offset).size(target.sizeBytes);
            VK14.vkCmdCopyBuffer(this.buffer, source.handle, target.handle, region);
        }
    }

    /** Into a buffer of vanilla's. None of the regions may overlap in there. */
    public void copy(SunflowerBuffer source, GpuBuffer target, Collection<Region> regions) {
        long targetHandle = ((VulkanGpuBuffer) target).vkBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer copies = VkBufferCopy.malloc(REGIONS_PER_COPY, stack);
            int left = regions.size();
            for (Region region : regions) {
                copies.get().srcOffset(region.source).dstOffset(region.target).size(region.sizeBytes);
                left--;
                if (left == 0 || !copies.hasRemaining()) {
                    VK14.vkCmdCopyBuffer(this.buffer, source.handle, targetHandle, copies.flip());
                    copies.clear();
                }
            }
        }
    }

    /** Fills all of {@code target} with the corner of {@code source} around its first pixel. */
    public void copy(ImageView source, SunflowerImage target) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
            region.srcSubresource().aspectMask(VK14.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstSubresource().aspectMask(VK14.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.extent().set(target.width, target.height, 1);
            VK14.vkCmdCopyImage(this.buffer, source.image(), VK14.VK_IMAGE_LAYOUT_GENERAL,
                    target.handle, VK14.VK_IMAGE_LAYOUT_GENERAL, region);
        }
    }

    /** Row by row, without gaps. */
    public void copy(SunflowerImage source, SunflowerBuffer target) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.imageSubresource().aspectMask(VK14.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.imageExtent().set(source.width, source.height, 1);
            VK14.vkCmdCopyImageToBuffer(
                    this.buffer, source.handle, VK14.VK_IMAGE_LAYOUT_GENERAL, target.handle, region);
        }
    }

    /** Gives every pixel of an image without mip levels this color. */
    public void clear(SunflowerImage image, float red, float green, float blue, float alpha) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearColorValue color = VkClearColorValue.calloc(stack)
                    .float32(0, red).float32(1, green).float32(2, blue).float32(3, alpha);
            VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                    .set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            VK14.vkCmdClearColorImage(this.buffer, image.handle, VK14.VK_IMAGE_LAYOUT_GENERAL, color, range);
        }
    }
}
