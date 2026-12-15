package com.synsenetwork.sunflower.client.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import org.lwjgl.vulkan.EXTMemoryBudget;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRDeferredHostOperations;
import org.lwjgl.vulkan.KHRRayQuery;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The device extensions and features the game can't start without. */
public final class RayTracingFeatures {
    private static final VulkanPNextStruct ACCELERATION_STRUCTURE =
            new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class);
    private static final VulkanPNextStruct RAY_QUERY = new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class);

    public static final FeatureSet SUNFLOWER_RT = new FeatureSet(
            "Sunflower ray tracing",
            Set.of(
                    KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME,
                    KHRRayQuery.VK_KHR_RAY_QUERY_EXTENSION_NAME,
                    KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME
            ),
            Stream.of(
                    features(VulkanFeatureSets.VK10_FEATURES_STRUCT,
                            "shaderStorageImageReadWithoutFormat", "shaderStorageImageWriteWithoutFormat",
                            // R8_UNORM, the sun shadow image.
                            "shaderStorageImageExtendedFormats"),
                    features(VulkanFeatureSets.VK12_FEATURES_STRUCT,
                            "bufferDeviceAddress", "scalarBlockLayout", "descriptorIndexing", "runtimeDescriptorArray",
                            "shaderSampledImageArrayNonUniformIndexing", "descriptorBindingPartiallyBound",
                            "descriptorBindingVariableDescriptorCount",
                            "descriptorBindingSampledImageUpdateAfterBind"),
                    features(ACCELERATION_STRUCTURE, "accelerationStructure"),
                    features(RAY_QUERY, "rayQuery")
            ).flatMap(features -> features).collect(Collectors.toUnmodifiableSet())
    );

    public static final FeatureSet MEMORY_BUDGET = new FeatureSet(
            "Memory budget",
            Set.of(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME),
            Set.of()
    );

    private RayTracingFeatures() {
    }

    private static Stream<VulkanFeature> features(VulkanPNextStruct struct, String... names) {
        return Stream.of(names).map(name -> new VulkanFeature(struct, name));
    }
}
