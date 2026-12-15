package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.LongBuffer;

/** A 2D colour image and its view, kept in {@code VK_IMAGE_LAYOUT_GENERAL} like vanilla's textures. */
public final class VkImageAlloc implements AutoCloseable {
    private final VkContext ctx;
    private final long allocation;
    public final long handle;
    public final long view;
    public final int width;
    public final int height;
    public final long sizeBytes;
    /** One view per mip level, as a shader can only write to a single one. */
    private final long[] levelViews;
    private boolean closed;

    public VkImageAlloc(VkContext ctx, String label, int format, int width, int height, int usage) {
        this(ctx, label, format, width, height, usage, 1);
    }

    public VkImageAlloc(VkContext ctx, String label, int format, int width, int height, int usage, int levels) {
        this.ctx = ctx;
        this.width = width;
        this.height = height;
        this.levelViews = new long[levels];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var imageInfo = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(VK12.VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(levels)
                    .arrayLayers(1)
                    .samples(VK12.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK12.VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK12.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(width, height, 1);

            var allocationInfo = VmaAllocationCreateInfo.calloc(stack).usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            var allocationResult = VmaAllocationInfo.calloc(stack);
            LongBuffer pImage = stack.mallocLong(1);
            PointerBuffer pAllocation = stack.mallocPointer(1);
            ctx.check(Vma.vmaCreateImage(ctx.vma(), imageInfo, allocationInfo, pImage, pAllocation, allocationResult),
                    "Failed to allocate image " + label);
            this.handle = pImage.get(0);
            this.allocation = pAllocation.get(0);
            this.sizeBytes = allocationResult.size();

            var viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(this.handle)
                    .viewType(VK12.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);
            viewInfo.subresourceRange().set(VK12.VK_IMAGE_ASPECT_COLOR_BIT, 0, levels, 0, 1);

            LongBuffer pView = stack.mallocLong(1);
            ctx.check(VK12.vkCreateImageView(ctx.vkDevice(), viewInfo, null, pView), "Failed to create view of " + label);
            this.view = pView.get(0);

            for (int level = 0; level < levels; level++) {
                viewInfo.subresourceRange().baseMipLevel(level).levelCount(1);
                ctx.check(VK12.vkCreateImageView(ctx.vkDevice(), viewInfo, null, pView),
                        "Failed to create view of " + label + " level " + level);
                this.levelViews[level] = pView.get(0);
            }
        }

        ctx.label(VK12.VK_OBJECT_TYPE_IMAGE, this.handle, "Sunflower " + label);
        this.enterGeneralLayout();
    }

    public int levels() {
        return this.levelViews.length;
    }

    public long levelView(int level) {
        return this.levelViews[level];
    }

    private void enterGeneralLayout() {
        this.ctx.runTransient(cb -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
                        .dstAccessMask(VK12.VK_ACCESS_MEMORY_READ_BIT | VK12.VK_ACCESS_MEMORY_WRITE_BIT)
                        .oldLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED)
                        .newLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                        .image(this.handle);
                barrier.subresourceRange().set(VK12.VK_IMAGE_ASPECT_COLOR_BIT, 0, this.levels(), 0, 1);

                VK12.vkCmdPipelineBarrier(cb, VK12.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK12.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
            }
        });
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.ctx.queueForDestroy(() -> {
            VK12.vkDestroyImageView(this.ctx.vkDevice(), this.view, null);
            for (long levelView : this.levelViews) {
                VK12.vkDestroyImageView(this.ctx.vkDevice(), levelView, null);
            }
            Vma.vmaDestroyImage(this.ctx.vma(), this.handle, this.allocation);
        });
    }
}
