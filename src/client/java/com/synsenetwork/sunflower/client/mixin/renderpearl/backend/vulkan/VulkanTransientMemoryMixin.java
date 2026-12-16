package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.mojang.renderpearl.backend.util.TransientBlockAllocator;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.synsenetwork.sunflower.client.vulkan.EarlySubmit;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(VulkanTransientMemory.class)
public abstract class VulkanTransientMemoryMixin implements EarlySubmit.Staging {
    @Shadow
    @Final
    private VulkanDevice device;

    @Shadow
    @Final
    private TransientBlockAllocator<?> gpuMappedBlockAllocator;

    @Shadow
    private boolean anyCommandRecorded;

    @Shadow
    private VkCommandBuffer commandBuffer;

    @Override
    public void sunflower$endCommands() {
        // Without memory that both CPU and GPU reach, the early submission copies a block as it is now. What comes
        // later needs a new block, whose copy goes with the rest of the frame.
        this.gpuMappedBlockAllocator.rotate();
        if (this.anyCommandRecorded) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VulkanCommandEncoder.memoryBarrier(this.commandBuffer, stack);
            }
        }

        VulkanUtils.crashIfFailure(this.device, VK12.vkEndCommandBuffer(this.commandBuffer),
                "Failed to end staging command buffer");
        this.commandBuffer = null;
    }
}
