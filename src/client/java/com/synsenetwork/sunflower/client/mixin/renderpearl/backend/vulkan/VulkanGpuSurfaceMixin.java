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
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import it.unimi.dsi.fastutil.longs.LongList;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.IntBuffer;

/**
 * Lets {@link FramePresenter} show a generated picture before each frame: where vanilla makes its swapchain, and where
 * it acquires, fills and presents an image of it.
 */
@Mixin(VulkanGpuSurface.class)
public abstract class VulkanGpuSurfaceMixin {
    @Shadow
    @Final
    private VkQueue presentQueue;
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

    /** Vanilla makes a new swapchain for a suboptimal one before the next frame. */
    @ModifyReturnValue(method = "isSuboptimal", at = @At("RETURN"))
    private boolean sunflower$replaceForFrameGeneration(boolean original) {
        FramePresenter presenter = this.sunflower$presenter();
        return original || presenter != null && presenter.wantsOtherSwapchain();
    }

    /** As vanilla's own {@code present} does, for what was presented from elsewhere. */
    @Inject(method = "acquireNextTexture", at = @At("HEAD"))
    private void sunflower$heedPresentResults(CallbackInfo ci) {
        FramePresenter presenter = this.sunflower$presenter();
        if (presenter == null) {
            return;
        }

        int result = presenter.takePresentResult();
        if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
            this.swapchainSuboptimal = true;
            this.swapchainOutOfDate = true;
            this.eatenException = new SurfaceException("Failed to present image, swapchain out of date");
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
                : presenter.acquire(device, swapchain, timeoutNs, semaphore, pImageIndex);
    }

    @Inject(method = "blitFromTexture", at = @At("HEAD"))
    private void sunflower$showGeneratedPicture(CommandEncoderBackend commandEncoder, GpuTextureView textureView,
                                                CallbackInfo ci) {
        FramePresenter presenter = this.sunflower$presenter();
        if (presenter == null) {
            return;
        }

        presenter.showBetween((VulkanCommandEncoder) commandEncoder, this.swapchain, this.swapchainImages,
                this.presentSemaphores, this.swapchainWidth, this.swapchainHeight,
                ((VulkanGpuTexture) textureView.texture()).vkImage(), textureView.getWidth(0),
                textureView.getHeight(0));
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
        }
    }
}
