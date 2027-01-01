package com.synsenetwork.sunflower.client.gpu.memory;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCopyMemoryToImageInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkHostImageLayoutTransitionInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryToImageCopy;

import java.nio.LongBuffer;
import java.util.List;

/** A 2D or 3D colour image and its view, kept in {@code VK_IMAGE_LAYOUT_GENERAL} like vanilla's textures. */
public final class SunflowerImage implements AutoCloseable {
    private final Gpu gpu;
    private final long allocation;
    public final long handle;
    /** All of it, with every mip level. */
    public final ImageView view;
    public final PixelFormat format;
    public final int width;
    public final int height;
    /** 1 for a 2D image. */
    public final int depth;
    public final long sizeBytes;
    /** One per mip level, as a shader can only write to a single one. */
    private final ImageView[] levelViews;
    private boolean closed;

    public SunflowerImage(Gpu gpu, String label, PixelFormat format, int width, int height, ImageUse... uses) {
        this(gpu, label, format, width, height, 1, 1, uses);
    }

    /** For {@link ImageSlot}. A {@code depth} above 1 makes it a 3D image. */
    SunflowerImage(Gpu gpu, String label, PixelFormat format, int width, int height, int depth, int levels,
                   ImageUse... uses) {
        this.gpu = gpu;
        this.format = format;
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.levelViews = new ImageView[levels];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(depth > 1 ? VK14.VK_IMAGE_TYPE_3D : VK14.VK_IMAGE_TYPE_2D)
                    .format(format.vulkan)
                    .mipLevels(levels)
                    .arrayLayers(1)
                    .samples(VK14.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK14.VK_IMAGE_TILING_OPTIMAL)
                    .usage(ImageUse.flags(uses))
                    .sharingMode(VK14.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK14.VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(width, height, depth);

            VmaAllocationCreateInfo allocationInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            VmaAllocationInfo allocationResult = VmaAllocationInfo.calloc(stack);
            LongBuffer pImage = stack.mallocLong(1);
            PointerBuffer pAllocation = stack.mallocPointer(1);
            gpu.check(Vma.vmaCreateImage(gpu.vma(), imageInfo, allocationInfo, pImage, pAllocation, allocationResult),
                    "Failed to allocate image " + label);
            this.handle = pImage.get(0);
            this.allocation = pAllocation.get(0);
            this.sizeBytes = allocationResult.size();
            gpu.profiler.allocation(label, allocationResult.memoryType(), this.sizeBytes, false);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(this.handle)
                    .viewType(depth > 1 ? VK14.VK_IMAGE_VIEW_TYPE_3D : VK14.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format.vulkan);
            viewInfo.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, levels, 0, 1);

            LongBuffer pView = stack.mallocLong(1);
            gpu.check(VK14.vkCreateImageView(gpu.vkDevice(), viewInfo, null, pView),
                    "Failed to create view of " + label);
            this.view = new ImageView(this.handle, pView.get(0), width, height);

            for (int level = 0; level < levels; level++) {
                viewInfo.subresourceRange().baseMipLevel(level).levelCount(1);
                gpu.check(VK14.vkCreateImageView(gpu.vkDevice(), viewInfo, null, pView),
                        "Failed to create view of " + label + " level " + level);
                this.levelViews[level] = new ImageView(this.handle, pView.get(0),
                        Math.max(width >> level, 1), Math.max(height >> level, 1));
            }
        }

        gpu.label(VK14.VK_OBJECT_TYPE_IMAGE, this.handle, "Sunflower " + label);
        if (List.of(uses).contains(ImageUse.CPU_TARGET)) {
            this.enterGeneralLayoutOnHost();
        } else {
            this.enterGeneralLayout();
        }
    }

    /**
     * From the CPU right away, which needs {@link ImageUse#CPU_TARGET}.
     *
     * @param pixelsAddress of all pixels in this image's format, row by row without gaps
     */
    public void write(long pixelsAddress) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryToImageCopy.Buffer region = VkMemoryToImageCopy.calloc(1, stack)
                    .sType$Default().pHostPointer(pixelsAddress);
            region.imageSubresource().aspectMask(VK14.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.imageExtent().set(this.width, this.height, this.depth);

            VkCopyMemoryToImageInfo info = VkCopyMemoryToImageInfo.calloc(stack).sType$Default()
                    .dstImage(this.handle)
                    .dstImageLayout(VK14.VK_IMAGE_LAYOUT_GENERAL)
                    .pRegions(region);
            this.gpu.check(VK14.vkCopyMemoryToImage(this.gpu.vkDevice(), info), "Failed to write an image");
        }
    }

    public int levels() {
        return this.levelViews.length;
    }

    public ImageView levelView(int level) {
        return this.levelViews[level];
    }

    /** On the CPU if it is going to write to the image, as that happens right away. */
    private void enterGeneralLayoutOnHost() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkHostImageLayoutTransitionInfo.Buffer transition = VkHostImageLayoutTransitionInfo.calloc(1, stack)
                    .sType$Default()
                    .image(this.handle)
                    .oldLayout(VK14.VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK14.VK_IMAGE_LAYOUT_GENERAL);
            transition.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, this.levels(), 0, 1);
            this.gpu.check(VK14.vkTransitionImageLayout(this.gpu.vkDevice(), transition),
                    "Failed to change the layout of an image");
        }
    }

    private void enterGeneralLayout() {
        this.gpu.record(commands -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack).sType$Default()
                        .dstStageMask(VK14.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT)
                        .dstAccessMask(VK14.VK_ACCESS_2_MEMORY_READ_BIT | VK14.VK_ACCESS_2_MEMORY_WRITE_BIT)
                        .oldLayout(VK14.VK_IMAGE_LAYOUT_UNDEFINED)
                        .newLayout(VK14.VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(VK14.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK14.VK_QUEUE_FAMILY_IGNORED)
                        .image(this.handle);
                barrier.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, this.levels(), 0, 1);

                VK14.vkCmdPipelineBarrier2(commands.buffer,
                        VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barrier));
            }
        });
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.gpu.queueForDestroy(() -> {
            VK14.vkDestroyImageView(this.gpu.vkDevice(), this.view.handle(), null);
            for (ImageView levelView : this.levelViews) {
                VK14.vkDestroyImageView(this.gpu.vkDevice(), levelView.handle(), null);
            }
            Vma.vmaDestroyImage(this.gpu.vma(), this.handle, this.allocation);
        });
    }
}
