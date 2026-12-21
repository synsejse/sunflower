package com.synsenetwork.sunflower.client.render.hdr;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.nio.IntBuffer;

/**
 * Whether the display gets HDR, and how bright. The swapchain stays vanilla's: where vanilla makes one,
 * {@code VulkanGpuSurfaceMixin} has {@link #chooseFormat} give it an HDR10 or scRGB format if the player wants HDR and
 * the surface offers one that vanilla's blit can fill. Render thread only.
 */
public final class HdrDisplay {
    public static final int MIN_PAPER_WHITE_NITS = 80;
    public static final int MAX_PAPER_WHITE_NITS = 400;
    public static final int MIN_PEAK_NITS = 400;
    public static final int MAX_PEAK_NITS = 4000;

    private final SunflowerVulkanContext ctx;
    /** Of the swapchain as it is. */
    private int colorSpace = KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
    /** Whether the swapchain was made for a player who wanted HDR, whatever came of it. */
    private boolean madeForHdr;
    private boolean closed;
    /** What the surface could show, for the report. */
    private @Nullable String supportedFormat;
    private @Nullable String unavailable;

    public HdrDisplay(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    public boolean isHdr() {
        return !this.closed && this.colorSpace != KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
    }

    /** HDR10 takes Rec. 2020 colors with the PQ curve. Otherwise an HDR display takes scRGB, which is linear. */
    public boolean isHdr10() {
        return this.colorSpace == EXTSwapchainColorspace.VK_COLOR_SPACE_HDR10_ST2084_EXT;
    }

    /** That of the swapchain, which changes when the display does. */
    public int colorSpace() {
        return this.colorSpace;
    }

    /** The brightness of white in menus and text, and of a white surface in daylight. */
    public int paperWhiteNits() {
        return Math.clamp(SunflowerConfig.HANDLER.instance().paperWhite, MIN_PAPER_WHITE_NITS, MAX_PAPER_WHITE_NITS);
    }

    public int peakNits() {
        return Math.clamp(SunflowerConfig.HANDLER.instance().peakBrightness, MIN_PEAK_NITS, MAX_PEAK_NITS);
    }

    /** How many times brighter than paper white the picture may get. */
    public float headroom() {
        return (float) this.peakNits() / this.paperWhiteNits();
    }

    public String status() {
        if (this.isHdr()) {
            return this.supportedFormat + " (" + this.paperWhiteNits() + " nits white, "
                    + this.peakNits() + " nits peak)";
        }
        if (this.unavailable != null) {
            return "SDR (HDR unavailable: " + this.unavailable + ")";
        }
        return "SDR (HDR support: " + (this.supportedFormat == null ? "Unchecked" : this.supportedFormat) + ")";
    }

    /** Why selecting HDR leaves the output in SDR, or null if supported or still unchecked. */
    public @Nullable String whyNot() {
        return this.unavailable;
    }

    private boolean isWanted() {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        return !this.closed && config.enabled && config.hdr;
    }

    /** Vanilla can recreate the swapchain and blit one last frame after the renderer has released its images. */
    void close() {
        this.closed = true;
    }

    /** Whether the player has turned HDR on or off since vanilla made its swapchain. */
    public boolean wantsOtherSwapchain() {
        return this.madeForHdr != this.isWanted();
    }

    /**
     * Gives the swapchain that vanilla is about to make an HDR format, if that is wanted and there is one. It asks
     * every time, as the formats of a surface change with the display that its window is on.
     */
    public void chooseFormat(long surface, VkSwapchainCreateInfoKHR swapchain) {
        this.madeForHdr = this.isWanted();
        this.colorSpace = KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
        this.probe(surface, this.madeForHdr ? swapchain : null);
    }

    /** Only a successful creation makes the selected color space active. */
    public void created(VkSwapchainCreateInfoKHR swapchain) {
        this.colorSpace = swapchain.imageColorSpace();
    }

    /** For the report: vanilla makes its first swapchain before there is a renderer to ask. */
    public void probeOnce(long surface) {
        if (this.supportedFormat == null && this.unavailable == null) {
            this.probe(surface, null);
        }
    }

    /** The swapchain could not be made as {@link #chooseFormat} left it, and vanilla's own format is tried next. */
    public void fallBackToSdr(int result) {
        this.supportedFormat = null;
        this.unavailable = "Swapchain failed (VkResult " + result + ")";
        Sunflower.LOGGER.warn("Retrying in SDR: {}", this.unavailable);
    }

    /** @param swapchain gets the format that is found, {@code null} to only look */
    private void probe(long surface, @Nullable VkSwapchainCreateInfoKHR swapchain) {
        this.supportedFormat = null;
        this.unavailable = "VK_EXT_swapchain_colorspace is missing";
        VkPhysicalDevice gpu = this.ctx.vkDevice().getPhysicalDevice();
        if (!gpu.getInstance().getCapabilities().VK_EXT_swapchain_colorspace) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            this.unavailable = "The GPU cannot blit FP16 images";
            // The picture for the display is FP16, and vanilla blits it to the swapchain.
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceFormatProperties(gpu, VK12.VK_FORMAT_R16G16B16A16_SFLOAT, properties);
            if ((properties.optimalTilingFeatures() & VK12.VK_FORMAT_FEATURE_BLIT_SRC_BIT) == 0) {
                return;
            }

            this.unavailable = "Could not read the display formats";
            IntBuffer count = stack.mallocInt(1);
            if (KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, count, null) != VK12.VK_SUCCESS
                    || count.get(0) == 0) {
                return;
            }
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(count.get(0), stack);
            if (KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, count, formats) != VK12.VK_SUCCESS) {
                return;
            }

            this.unavailable = "The surface offers no usable HDR10 or scRGB format";
            for (VkSurfaceFormatKHR candidate : formats) {
                int format = candidate.format();
                int space = candidate.colorSpace();
                boolean hdr10 = space == EXTSwapchainColorspace.VK_COLOR_SPACE_HDR10_ST2084_EXT
                        && (format == VK12.VK_FORMAT_A2B10G10R10_UNORM_PACK32
                        || format == VK12.VK_FORMAT_A2R10G10B10_UNORM_PACK32);
                boolean scRgb = space == EXTSwapchainColorspace.VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT
                        && format == VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
                if (!hdr10 && !scRgb) {
                    continue;
                }

                VK12.vkGetPhysicalDeviceFormatProperties(gpu, format, properties);
                if ((properties.optimalTilingFeatures() & VK12.VK_FORMAT_FEATURE_BLIT_DST_BIT) == 0) {
                    continue;
                }

                this.unavailable = null;
                this.supportedFormat = hdr10 ? "HDR10" : "scRGB";
                if (swapchain != null) {
                    swapchain.imageFormat(format).imageColorSpace(space);
                }
                // HDR10 is what displays take as it is, so scRGB is only for a surface without it.
                if (hdr10) {
                    break;
                }
            }
        }

        Sunflower.LOGGER.info("Display output: {}", this.status());
    }
}
