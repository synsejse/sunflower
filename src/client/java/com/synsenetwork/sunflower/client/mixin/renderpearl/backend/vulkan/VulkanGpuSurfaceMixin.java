package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.render.hdr.HdrDisplay;
import it.unimi.dsi.fastutil.longs.LongList;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

/**
 * Lets {@link FramePresenter} show a generated picture before each frame: where vanilla makes its swapchain, and where
 * it acquires, fills and presents an image of it. Lets {@code HdrOutput} show frames on an HDR display: where vanilla
 * makes its swapchain, and where it blits its main target to an image of it.
 */
@Mixin(VulkanGpuSurface.class)
public abstract class VulkanGpuSurfaceMixin {
    @Shadow
    @Final
    private VkQueue presentQueue;
    @Shadow
    @Final
    private long surface;
    @Shadow
    private long swapchain;
    @Shadow
    private int swapchainWidth;
    @Shadow
    private int swapchainHeight;
    @Shadow
    @Final
    private LongList swapchainImages;
    @Shadow
    private long[] presentSemaphores;
    @Shadow
    private int currentImageIndex;
    @Shadow
    private @Nullable SurfaceException eatenException;
    @Shadow
    private boolean swapchainSuboptimal;
    @Shadow
    private boolean swapchainOutOfDate;

    @Unique
    private @Nullable FramePresenter sunflower$presenter() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null ? null : renderer.framePresenter();
    }

    @ModifyArg(method = "configure", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;minImageCount(I)Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;"))
    private int sunflower$spareImages(int vanillaCount, @Local VkSurfaceCapabilitiesKHR capabilities) {
        FramePresenter presenter = this.sunflower$presenter();
        return presenter == null
                ? vanillaCount
                : presenter.imageCount(vanillaCount, capabilities.minImageCount(), capabilities.maxImageCount());
    }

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

        HdrDisplay display = renderer.hdr().display;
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
        return original || renderer != null && (renderer.framePresenter().wantsOtherSwapchain()
                || renderer.hdr().display.wantsOtherSwapchain());
    }

    /** As vanilla's own {@code present} does, for what was presented from elsewhere. */
    @Inject(method = "acquireNextTexture", at = @At("HEAD"))
    private void sunflower$heedPresentResults(CallbackInfo ci) {
        FramePresenter presenter = this.sunflower$presenter();
        if (presenter == null) {
            return;
        }

        int result = presenter.takePresentResult();
        // Whatever else went wrong, pictures that were never presented only come back with another swapchain.
        if (result < VK12.VK_SUCCESS) {
            this.swapchainSuboptimal = true;
            this.swapchainOutOfDate = true;
            this.eatenException = new SurfaceException("Failed to present image: " + result);
        } else if (result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            this.swapchainSuboptimal = true;
        }
    }

    @WrapOperation(method = "acquireNextTexture", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkAcquireNextImageKHR(Lorg/lwjgl/vulkan/VkDevice;JJJJLjava/nio/IntBuffer;)I"))
    private int sunflower$acquireBetweenPresents(VkDevice device, long swapchain, long timeoutNs, long semaphore,
                                                 long fence, IntBuffer pImageIndex, Operation<Integer> original) {
        FramePresenter presenter = this.sunflower$presenter();
        return presenter == null
                ? original.call(device, swapchain, timeoutNs, semaphore, fence, pImageIndex)
                : presenter.acquire(device, swapchain, timeoutNs, semaphore, fence, pImageIndex);
    }

    @Inject(method = "blitFromTexture", at = @At("HEAD"))
    private void sunflower$showGeneratedPicture(CommandEncoderBackend commandEncoder, GpuTextureView textureView,
                                                CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        int width = textureView.getWidth(0);
        int height = textureView.getHeight(0);
        renderer.hdr().prepare(this.surface, width, height);
        renderer.framePresenter().showBetween((VulkanCommandEncoder) commandEncoder, this.swapchain,
                this.swapchainImages, this.presentSemaphores, this.swapchainWidth, this.swapchainHeight,
                ((VulkanGpuTexture) textureView.texture()).vkImage(),
                ((VulkanGpuTextureView) textureView).vkImageView(), width, height);
    }

    /** An HDR display gets what {@code HdrOutput} makes of the main target, through the same blit. */
    @WrapOperation(method = "blitFromTexture", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCmdBlitImage(Lorg/lwjgl/vulkan/VkCommandBuffer;JIJILorg/lwjgl/vulkan/VkImageBlit$Buffer;I)V"))
    private void sunflower$presentHdr(VkCommandBuffer cb, long source, int sourceLayout, long swapchainImage,
                                      int swapchainLayout, VkImageBlit.Buffer regions, int filter,
                                      Operation<Void> original, @Local(argsOnly = true) GpuTextureView textureView) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.hdr().display.isHdr()) {
            source = renderer.hdr().present(new GpuCommands(renderer.gpu(), cb), source,
                    ((VulkanGpuTextureView) textureView).vkImageView());
        }
        original.call(cb, source, sourceLayout, swapchainImage, swapchainLayout, regions, filter);
    }

    @Inject(method = "present", at = @At("HEAD"), cancellable = true)
    private void sunflower$presentAtItsTime(CallbackInfo ci) {
        FramePresenter presenter = this.sunflower$presenter();
        if (presenter == null || this.swapchainOutOfDate) {
            return;
        }

        if (presenter.present(this.presentQueue, this.swapchain, this.currentImageIndex,
                this.presentSemaphores[this.currentImageIndex])) {
            this.currentImageIndex = -1;
            ci.cancel();
        }
    }

    @Inject(method = "destroySwapchain", at = @At("HEAD"))
    private void sunflower$finishPresents(CallbackInfo ci) {
        FramePresenter presenter = this.sunflower$presenter();
        if (presenter != null) {
            presenter.finishPresents();
            // What went wrong with this swapchain is no reason to replace the next one.
            presenter.takePresentResult();
        }
    }
}
