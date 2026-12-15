package com.synsenetwork.sunflower.client.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Enables buffer device addresses and (when supported) OS VRAM budget queries on vanilla's VMA allocator. */
@Mixin(VulkanBackend.class)
public abstract class VulkanBackendMixin {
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
