package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import org.lwjgl.vulkan.VK14;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Unlocks Vulkan 1.4. {@link VulkanBackendMixin} turns away devices that don't have it. */
@Mixin(VulkanInstance.class)
public abstract class VulkanInstanceMixin {
    @ModifyExpressionValue(method = "<init>", at = @At(value = "FIELD",
            target = "Lorg/lwjgl/vulkan/VK12;VK_API_VERSION_1_2:I"))
    private int sunflower$useVulkan14(int version) {
        return VK14.VK_API_VERSION_1_4;
    }
}
