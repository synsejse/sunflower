package com.synsenetwork.sunflower.client.vulkan.memory;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

/**
 * The place of an image that comes and goes with a setting or the size of the screen, empty at first. A new image holds
 * nothing and needs commands of its own, so {@link #fit} has to come before those of the frame.
 */
public final class ImageSlot {
    private final SunflowerVulkanContext ctx;
    private final String label;
    private final int format;
    private final int usage;
    private @Nullable SunflowerImage image;

    /** For an image that shaders write and read. */
    public ImageSlot(SunflowerVulkanContext ctx, String label, int format) {
        this(ctx, label, format, VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT);
    }

    /**
     * @param format {@code VkFormat}
     * @param usage  {@code VkImageUsageFlags}
     */
    public ImageSlot(SunflowerVulkanContext ctx, String label, int format, int usage) {
        this.ctx = ctx;
        this.label = label;
        this.format = format;
        this.usage = usage;
    }

    /** Makes the image anew unless it has this size already. */
    public void fit(int width, int height) {
        this.fit(width, height, 1, 1);
    }

    /** The same for a 3D image, or for a 2D one if {@code depth} is 1. */
    public void fitVolume(int width, int height, int depth) {
        this.fit(width, height, depth, 1);
    }

    /** The same for an image with mip levels. */
    public void fitLevels(int width, int height, int levels) {
        this.fit(width, height, 1, levels);
    }

    private void fit(int width, int height, int depth, int levels) {
        if (this.image != null && this.image.width == width && this.image.height == height
                && this.image.depth == depth && this.image.levels() == levels) {
            return;
        }

        this.release();
        this.image = new SunflowerImage(
                this.ctx, this.label, this.format, width, height, depth, this.usage, levels);
    }

    public boolean isEmpty() {
        return this.image == null;
    }

    /** {@code null} while the slot is empty. */
    public SunflowerImage get() {
        return this.image;
    }

    public long sizeBytes() {
        return this.image == null ? 0 : this.image.sizeBytes;
    }

    /** Empties the slot, which can be used again. */
    public void release() {
        if (this.image != null) {
            this.image.close();
            this.image = null;
        }
    }
}
