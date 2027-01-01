package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.hdr.HdrDisplay;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.LongBuffer;

/** Selects an HDR format for vanilla's swapchain and encodes the main target before vanilla blits it. */
@Mixin(VulkanGpuSurface.class)
public abstract class VulkanGpuSurfaceMixin {
    @Shadow
    @Final
    private long surface;

    /** The swapchain gets an HDR format if the player wants one and the surface has it. */
    @WrapOperation(method = "configure", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkCreateSwapchainKHR(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private int sunflower$chooseHdrFormat(VkDevice device, VkSwapchainCreateInfoKHR info,
                                          VkAllocationCallbacks allocator, LongBuffer pSwapchain,
                                          Operation<Integer> original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return original.call(device, info, allocator, pSwapchain);
        }

        HdrDisplay display = renderer.output.hdr.display;
        int vanillaFormat = info.imageFormat();
        int vanillaColorSpace = info.imageColorSpace();
        display.chooseFormat(this.surface, info);
        int result = original.call(device, info, allocator, pSwapchain);

        // A surface may offer a format that it then can't make a swapchain of.
        boolean refused = result == VK12.VK_ERROR_FORMAT_NOT_SUPPORTED
                || result == VK12.VK_ERROR_INITIALIZATION_FAILED;
        if (refused && info.imageColorSpace() != vanillaColorSpace) {
            display.fallBackToSdr(result);
            info.imageFormat(vanillaFormat).imageColorSpace(vanillaColorSpace);
            result = original.call(device, info, allocator, pSwapchain);
        }
        if (result == VK12.VK_SUCCESS) {
            display.created(info);
        }
        return result;
    }

    /** Vanilla makes a new swapchain for a suboptimal one before the next frame. */
    @ModifyReturnValue(method = "isSuboptimal", at = @At("RETURN"))
    private boolean sunflower$replaceSwapchain(boolean original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return original || renderer != null && renderer.output.hdr.display.wantsOtherSwapchain();
    }

    @Inject(method = "blitFromTexture", at = @At("HEAD"))
    private void sunflower$prepareHdr(CommandEncoderBackend commandEncoder, GpuTextureView textureView,
                                      CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            ImageView mainTarget = ImageView.of(textureView);
            renderer.output.hdr.prepare(this.surface, mainTarget.width(), mainTarget.height());
        }
    }

    /** An HDR display gets what {@code HdrOutput} makes of the main target, through the same blit. */
    @WrapOperation(method = "blitFromTexture", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCmdBlitImage(Lorg/lwjgl/vulkan/VkCommandBuffer;JIJILorg/lwjgl/vulkan/VkImageBlit$Buffer;I)V"))
    private void sunflower$presentHdr(VkCommandBuffer cb, long source, int sourceLayout, long swapchainImage,
                                      int swapchainLayout, VkImageBlit.Buffer regions, int filter,
                                      Operation<Void> original, @Local(argsOnly = true) GpuTextureView textureView) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.output.hdr.display.isHdr()) {
            GpuCommands commands = new GpuCommands(renderer.gpu, cb);
            source = renderer.output.hdr.present(commands, ImageView.of(textureView)).image();
        }
        original.call(cb, source, sourceLayout, swapchainImage, swapchainLayout, regions, filter);
    }
}
