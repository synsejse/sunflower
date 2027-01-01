package com.synsenetwork.sunflower.client.gpu;

import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.lwjgl.vulkan.KHRSurface;

/** How a display takes its pictures. */
public enum ColorSpace {
    /** Any display that isn't HDR. */
    SRGB(KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR),
    /** Rec. 2020 colors with the PQ curve. */
    HDR10(EXTSwapchainColorspace.VK_COLOR_SPACE_HDR10_ST2084_EXT),
    /** Linear, with the colors of sRGB and values beyond 1 for what is brighter or more colorful. */
    SCRGB(EXTSwapchainColorspace.VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT);

    private final int vulkan;

    ColorSpace(int vulkan) {
        this.vulkan = vulkan;
    }

    /**
     * {@link #SRGB} for all the others that a surface may offer, as vanilla's picture goes there unchanged.
     *
     * @param colorSpace {@code VkColorSpaceKHR}
     */
    public static ColorSpace of(int colorSpace) {
        return colorSpace == HDR10.vulkan ? HDR10 : colorSpace == SCRGB.vulkan ? SCRGB : SRGB;
    }
}
