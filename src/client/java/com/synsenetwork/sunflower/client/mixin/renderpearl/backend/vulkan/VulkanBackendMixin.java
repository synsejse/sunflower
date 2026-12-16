package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Requires Vulkan 1.4 where vanilla asks for 1.2. Enables buffer device addresses and (when supported) OS VRAM budget
 * queries on vanilla's VMA allocator.
 */
@Mixin(VulkanBackend.class)
public abstract class VulkanBackendMixin {
    @ModifyExpressionValue(method = "checkDeviceSuitability", at = @At(value = "FIELD",
            target = "Lorg/lwjgl/vulkan/VK12;VK_API_VERSION_1_2:I"))
    private static int sunflower$requireVulkan14(int version) {
        return VK14.VK_API_VERSION_1_4;
    }

    @ModifyExpressionValue(method = "checkDeviceSuitability", at = {
            @At(value = "CONSTANT", args = "stringValue=Device [{}] does not support Vulkan 1.2"),
            @At(value = "CONSTANT", args = "stringValue=VULKAN_CORE_1_2")})
    private static String sunflower$nameVulkan14(String message) {
        return message.replace("1.2", "1.4").replace("1_2", "1_4");
    }

    @ModifyArg(method = "createVma", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/util/vma/Vma;vmaCreateAllocator(Lorg/lwjgl/util/vma/VmaAllocatorCreateInfo;Lorg/lwjgl/PointerBuffer;)I"))
    private static VmaAllocatorCreateInfo sunflower$configureAllocator(
            VmaAllocatorCreateInfo info, @Local(argsOnly = true) VkDevice vkDevice) {
        int flags = info.flags() | Vma.VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT;
        if (vkDevice.getCapabilities().VK_EXT_memory_budget) {
            flags |= Vma.VMA_ALLOCATOR_CREATE_EXT_MEMORY_BUDGET_BIT;
        }

        return info.flags(flags);
    }
}
