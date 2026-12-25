package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import org.lwjgl.vulkan.EXTSurfaceMaintenance1;
import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.lwjgl.vulkan.KHRGetPhysicalDeviceProperties2;
import org.lwjgl.vulkan.KHRGetSurfaceCapabilities2;
import org.lwjgl.vulkan.VK14;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Set;

/**
 * Unlocks Vulkan 1.4, which {@link VulkanBackendMixin} turns away devices without, and the instance extensions that
 * an HDR swapchain and NVIDIA's NGX need.
 */
@Mixin(VulkanInstance.class)
public abstract class VulkanInstanceMixin {
    @Shadow
    @Final
    private Set<String> enabledExtensions;

    @ModifyExpressionValue(method = "<init>", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanInstance;getSupportedInstanceExtensions()Ljava/util/Set;"))
    private Set<String> sunflower$enableExtensions(Set<String> supported) {
        // Without it a surface only lists its SDR formats.
        if (supported.contains(EXTSwapchainColorspace.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME)) {
            this.enabledExtensions.add(EXTSwapchainColorspace.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME);
        }
        // Gamescope's layer, which offers HDR, enables swapchain maintenance on the device, and that needs these two.
        if (supported.contains(KHRGetSurfaceCapabilities2.VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME)
                && supported.contains(EXTSurfaceMaintenance1.VK_EXT_SURFACE_MAINTENANCE_1_EXTENSION_NAME)) {
            this.enabledExtensions.add(KHRGetSurfaceCapabilities2.VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME);
            this.enabledExtensions.add(EXTSurfaceMaintenance1.VK_EXT_SURFACE_MAINTENANCE_1_EXTENSION_NAME);
        }
        // Core by now, but NGX may ask for its functions by the names of the extension.
        if (supported.contains(
                KHRGetPhysicalDeviceProperties2.VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME)) {
            this.enabledExtensions.add(
                    KHRGetPhysicalDeviceProperties2.VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME);
        }
        return supported;
    }

    @ModifyExpressionValue(method = "<init>", at = @At(value = "FIELD",
            target = "Lorg/lwjgl/vulkan/VK12;VK_API_VERSION_1_2:I"))
    private int sunflower$useVulkan14(int version) {
        return VK14.VK_API_VERSION_1_4;
    }
}
