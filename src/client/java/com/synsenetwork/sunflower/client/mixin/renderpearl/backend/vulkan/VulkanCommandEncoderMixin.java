package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanQueue;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import com.synsenetwork.sunflower.client.vulkan.EarlySubmit;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * The first half of vanilla's {@code submit}, without moving on to the next frame. The swapchain's semaphores only
 * come into it with the blit at the end of a frame, so none of them ends up in the early part.
 */
@Mixin(VulkanCommandEncoder.class)
public abstract class VulkanCommandEncoderMixin implements EarlySubmit.Encoder {
    @Shadow
    @Final
    private VulkanDevice device;

    @Shadow
    @Final
    private VulkanTransientMemory transientMemory;

    @Shadow
    private VulkanQueue.Submission submissionBuilder;

    @Shadow
    public abstract void signalSemaphore(long vkSemaphore, long value, long stageMask);

    @Override
    public void sunflower$submitEarly(long timelineSemaphore, long value) {
        // Ends the open command buffers too, and throws inside of a render pass.
        this.signalSemaphore(timelineSemaphore, value, KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR);
        ((EarlySubmit.Staging) this.transientMemory).sunflower$endCommands();
        this.submissionBuilder.close();

        this.submissionBuilder = this.device.graphicsQueue().beginSubmit();
        this.transientMemory.beginSubmit();
    }
}
