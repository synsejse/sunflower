package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.backend.vulkan.VulkanQueue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Vulkan lets one thread at a time use a queue, and with frame generation another one presents on vanilla's. See
 * {@code FramePacer}.
 */
@Mixin(VulkanQueue.Submission.class)
public abstract class VulkanQueueSubmissionMixin {
    @WrapMethod(method = "close")
    private void sunflower$submitBetweenPresents(Operation<Void> original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            original.call();
            return;
        }

        renderer.output.framePresenter.exclusively(original::call);
    }
}
