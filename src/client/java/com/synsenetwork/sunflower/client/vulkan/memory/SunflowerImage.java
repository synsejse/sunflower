package com.synsenetwork.sunflower.client.vulkan.memory;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkHostImageLayoutTransitionInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.LongBuffer;

/** A 2D or 3D colour image and its view, kept in {@code VK_IMAGE_LAYOUT_GENERAL} like vanilla's textures. */
public final class SunflowerImage implements AutoCloseable {
    private final SunflowerVulkanContext ctx;
    private final long allocation;
    public final long handle;
    public final long view;
    /** {@code VkFormat} */
    public final int format;
    public final int width;
    public final int height;
    /** 1 for a 2D image. */
    public final int depth;
    public final long sizeBytes;
    /** One view per mip level, as a shader can only write to a single one. */
    private final long[] levelViews;
    private boolean closed;

    public SunflowerImage(SunflowerVulkanContext ctx, String label, int format, int width, int height, int usage) {
        this(ctx, label, format, width, height, usage, 1);
    }

    public SunflowerImage(SunflowerVulkanContext ctx, String label, int format, int width, int height, int usage,
                          int levels) {
        this(ctx, label, format, width, height, 1, usage, levels);
    }

    /** A 3D image. */
    public static SunflowerImage volume(SunflowerVulkanContext ctx, String label, int format, int width, int height,
                                        int depth, int usage) {
        return new SunflowerImage(ctx, label, format, width, height, depth, usage, 1);
    }

    private SunflowerImage(SunflowerVulkanContext ctx, String label, int format, int width, int height, int depth,
                           int usage, int levels) {
        this.ctx = ctx;
        this.format = format;
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.levelViews = new long[levels];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(depth > 1 ? VK14.VK_IMAGE_TYPE_3D : VK14.VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(levels)
                    .arrayLayers(1)
                    .samples(VK14.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK14.VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK14.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK14.VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(width, height, depth);

            VmaAllocationCreateInfo allocationInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            VmaAllocationInfo allocationResult = VmaAllocationInfo.calloc(stack);
            LongBuffer pImage = stack.mallocLong(1);
            PointerBuffer pAllocation = stack.mallocPointer(1);
            ctx.check(Vma.vmaCreateImage(ctx.vma(), imageInfo, allocationInfo, pImage, pAllocation, allocationResult),
                    "Failed to allocate image " + label);
            this.handle = pImage.get(0);
            this.allocation = pAllocation.get(0);
            this.sizeBytes = allocationResult.size();
            ctx.profiler.allocation(label, allocationResult.memoryType(), this.sizeBytes, false);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(this.handle)
                    .viewType(depth > 1 ? VK14.VK_IMAGE_VIEW_TYPE_3D : VK14.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);
            viewInfo.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, levels, 0, 1);

            LongBuffer pView = stack.mallocLong(1);
            ctx.check(VK14.vkCreateImageView(ctx.vkDevice(), viewInfo, null, pView),
                    "Failed to create view of " + label);
            this.view = pView.get(0);

            for (int level = 0; level < levels; level++) {
                viewInfo.subresourceRange().baseMipLevel(level).levelCount(1);
                ctx.check(VK14.vkCreateImageView(ctx.vkDevice(), viewInfo, null, pView),
                        "Failed to create view of " + label + " level " + level);
                this.levelViews[level] = pView.get(0);
            }
        }

        ctx.label(VK14.VK_OBJECT_TYPE_IMAGE, this.handle, "Sunflower " + label);
        if ((usage & VK14.VK_IMAGE_USAGE_HOST_TRANSFER_BIT) != 0) {
            this.enterGeneralLayoutOnHost();
        } else {
            this.enterGeneralLayout();
        }
    }

    public int levels() {
        return this.levelViews.length;
    }

    public long levelView(int level) {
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
            this.ctx.check(VK14.vkTransitionImageLayout(this.ctx.vkDevice(), transition),
                    "Failed to change the layout of an image");
        }
    }

    private void enterGeneralLayout() {
        this.ctx.runTransient(cb -> {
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

                VK14.vkCmdPipelineBarrier2(cb,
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
        this.ctx.queueForDestroy(() -> {
            VK14.vkDestroyImageView(this.ctx.vkDevice(), this.view, null);
            for (long levelView : this.levelViews) {
                VK14.vkDestroyImageView(this.ctx.vkDevice(), levelView, null);
            }
            Vma.vmaDestroyImage(this.ctx.vma(), this.handle, this.allocation);
        });
    }
}
