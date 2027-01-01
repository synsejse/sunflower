package com.synsenetwork.sunflower.client.gpu;

import org.lwjgl.vulkan.VK14;

/**
 * What the texels of our images hold: the channels and their bits. Those are shares from 0 to 1, or floats with an
 * {@code F}, or whole numbers with {@code UI}.
 */
public enum PixelFormat {
    R8(VK14.VK_FORMAT_R8_UNORM),
    RG8(VK14.VK_FORMAT_R8G8_UNORM),
    RGBA8(VK14.VK_FORMAT_R8G8B8A8_UNORM),
    /** Small floats without a sign, for light. */
    R11G11B10F(VK14.VK_FORMAT_B10G11R11_UFLOAT_PACK32),
    R16F(VK14.VK_FORMAT_R16_SFLOAT),
    RG16F(VK14.VK_FORMAT_R16G16_SFLOAT),
    RGBA16F(VK14.VK_FORMAT_R16G16B16A16_SFLOAT),
    R32F(VK14.VK_FORMAT_R32_SFLOAT),
    RGBA32F(VK14.VK_FORMAT_R32G32B32A32_SFLOAT),
    R8UI(VK14.VK_FORMAT_R8_UINT),
    R16UI(VK14.VK_FORMAT_R16_UINT),
    R32UI(VK14.VK_FORMAT_R32_UINT),
    RG32UI(VK14.VK_FORMAT_R32G32_UINT),
    RGBA32UI(VK14.VK_FORMAT_R32G32B32A32_UINT);

    /** {@code VkFormat}, for this package and the libraries of the vendors. */
    public final int vulkan;

    PixelFormat(int vulkan) {
        this.vulkan = vulkan;
    }
}
