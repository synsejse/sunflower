package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(VulkanCommandEncoder.class)
public interface VulkanCommandEncoderAccessor {
    @Accessor("checkpointStorage")
    CheckpointExtension.CheckpointStorage sunflower$checkpoints();
}
