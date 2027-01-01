package com.synsenetwork.sunflower.client.gpu.memory;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;

/**
 * An image as passes read, write and draw into it, whether ours or vanilla's, or one mip level of it. It doesn't keep
 * the image alive.
 *
 * @param image  {@code VkImage}, for this package and the libraries of the vendors
 * @param handle {@code VkImageView}, for the same
 */
public record ImageView(long image, long handle, int width, int height) {
    public static ImageView of(GpuTextureView view) {
        VulkanGpuTextureView vulkanView = (VulkanGpuTextureView) view;
        return new ImageView(vulkanView.texture().vkImage(), vulkanView.vkImageView(),
                view.getWidth(0), view.getHeight(0));
    }

    public static ImageView colorOf(RenderTarget target) {
        return of(target.getColorTextureView());
    }

    public static ImageView depthOf(RenderTarget target) {
        return of(target.getDepthTextureView());
    }
}
