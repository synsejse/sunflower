package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Makes vanilla's terrain vertex buffers usable in place: as BLAS build input and from shaders by address. */
@Mixin(VulkanConst.class)
public abstract class VulkanConstMixin {
    @ModifyReturnValue(method = "bufferUsageToVk", at = @At("RETURN"))
    private static int sunflower$rayTraceableVertices(int vkUsage, @Local(argsOnly = true) int usage) {
        if ((usage & GpuBuffer.USAGE_VERTEX) == 0) {
            return vkUsage;
        }

        return vkUsage | VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
    }
}
