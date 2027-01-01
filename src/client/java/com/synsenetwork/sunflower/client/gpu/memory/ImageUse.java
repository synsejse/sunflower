package com.synsenetwork.sunflower.client.gpu.memory;

import org.lwjgl.vulkan.VK14;

/** What an image is for, besides shaders that read it, which all of ours allow. */
public enum ImageUse {
    /** Compute shaders write it, as {@code Binding.OUTPUT}. */
    OUTPUT(VK14.VK_IMAGE_USAGE_STORAGE_BIT),
    /** A {@code GraphicsPipeline} draws into it. */
    DRAW_TARGET(VK14.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT),
    COPY_SOURCE(VK14.VK_IMAGE_USAGE_TRANSFER_SRC_BIT),
    /** Copies and clears fill it. */
    COPY_TARGET(VK14.VK_IMAGE_USAGE_TRANSFER_DST_BIT),
    /** The CPU fills it right away, without commands. */
    CPU_TARGET(VK14.VK_IMAGE_USAGE_HOST_TRANSFER_BIT);

    private final int vulkan;

    ImageUse(int vulkan) {
        this.vulkan = vulkan;
    }

    /** {@code VkImageUsageFlags} */
    static int flags(ImageUse... uses) {
        int flags = VK14.VK_IMAGE_USAGE_SAMPLED_BIT;
        for (ImageUse use : uses) {
            flags |= use.vulkan;
        }
        return flags;
    }
}
