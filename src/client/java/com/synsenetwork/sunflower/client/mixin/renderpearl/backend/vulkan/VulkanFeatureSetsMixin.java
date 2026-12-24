package com.synsenetwork.sunflower.client.mixin.renderpearl.backend.vulkan;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.synsenetwork.sunflower.client.vulkan.RayTracingFeatures;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.lwjgl.system.Platform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Set;

@Mixin(VulkanFeatureSets.class)
public abstract class VulkanFeatureSetsMixin {
    @ModifyReturnValue(method = "requiredFeatureSets", at = @At("RETURN"))
    private static Set<FeatureSet> sunflower$requireRayTracing(Set<FeatureSet> original) {
        Set<FeatureSet> sets = new ObjectOpenHashSet<>(original);
        sets.add(RayTracingFeatures.SUNFLOWER_RT);
        return sets;
    }

    @ModifyReturnValue(method = "optionalFeatureSets", at = @At("RETURN"))
    private static Set<FeatureSet> sunflower$addOptionalFeatures(Set<FeatureSet> original) {
        Set<FeatureSet> sets = new ObjectOpenHashSet<>(original);
        sets.add(RayTracingFeatures.MEMORY_BUDGET);
        sets.add(RayTracingFeatures.FSR_3);
        sets.add(RayTracingFeatures.FSR_4);
        sets.add(Platform.get() == Platform.WINDOWS
                ? RayTracingFeatures.FSR_4_ON_WINDOWS : RayTracingFeatures.FSR_4_ON_LINUX);
        sets.add(RayTracingFeatures.FSR_4_FRAME_GENERATION);
        sets.add(RayTracingFeatures.DLSS);
        return sets;
    }
}
