package com.synsenetwork.sunflower.client.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import org.lwjgl.vulkan.EXTCooperativeMatrixMaintenance1;
import org.lwjgl.vulkan.EXTMemoryBudget;
import org.lwjgl.vulkan.EXTShaderFloat8;
import org.lwjgl.vulkan.EXTShaderImageAtomicInt64;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRBufferDeviceAddress;
import org.lwjgl.vulkan.KHRComputeShaderDerivatives;
import org.lwjgl.vulkan.KHRCooperativeMatrix;
import org.lwjgl.vulkan.KHRDeferredHostOperations;
import org.lwjgl.vulkan.KHRPushDescriptor;
import org.lwjgl.vulkan.KHRRayQuery;
import org.lwjgl.vulkan.NVCooperativeMatrix2;
import org.lwjgl.vulkan.NVXBinaryImport;
import org.lwjgl.vulkan.NVXImageViewHandle;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceComputeShaderDerivativesFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceCooperativeMatrix2FeaturesNV;
import org.lwjgl.vulkan.VkPhysicalDeviceCooperativeMatrixFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceCooperativeMatrixMaintenance1FeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceHostImageCopyFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceMaintenance5Features;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceShaderFloat8FeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceShaderImageAtomicInt64FeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupSizeControlFeatures;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The device extensions and features the game can't start without, on top of Vulkan 1.4, and those it takes if the
 * device has them.
 *
 * <p>Never use {@code VkPhysicalDeviceVulkan13Features} or {@code 14Features}: they repeat the features of structs that
 * vanilla and this class chain, which Vulkan forbids.
 */
public final class RayTracingFeatures {
    /** Lets pipelines take SPIR-V without shader modules. */
    private static final VulkanPNextStruct MAINTENANCE_5 =
            new VulkanPNextStruct(VkPhysicalDeviceMaintenance5Features.class);
    /** The one part of Vulkan 1.4 here that devices may leave out, though current ray tracing drivers don't. */
    private static final VulkanPNextStruct HOST_IMAGE_COPY =
            new VulkanPNextStruct(VkPhysicalDeviceHostImageCopyFeatures.class);
    private static final VulkanPNextStruct ACCELERATION_STRUCTURE =
            new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class);
    private static final VulkanPNextStruct RAY_QUERY = new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class);
    private static final VulkanPNextStruct SUBGROUP_SIZE_CONTROL =
            new VulkanPNextStruct(VkPhysicalDeviceSubgroupSizeControlFeatures.class);
    private static final VulkanPNextStruct COMPUTE_SHADER_DERIVATIVES =
            new VulkanPNextStruct(VkPhysicalDeviceComputeShaderDerivativesFeaturesKHR.class);
    private static final VulkanPNextStruct COOPERATIVE_MATRIX =
            new VulkanPNextStruct(VkPhysicalDeviceCooperativeMatrixFeaturesKHR.class);
    private static final VulkanPNextStruct COOPERATIVE_MATRIX_MAINTENANCE_1 =
            new VulkanPNextStruct(VkPhysicalDeviceCooperativeMatrixMaintenance1FeaturesEXT.class);
    private static final VulkanPNextStruct COOPERATIVE_MATRIX_2 =
            new VulkanPNextStruct(VkPhysicalDeviceCooperativeMatrix2FeaturesNV.class);
    private static final VulkanPNextStruct SHADER_FLOAT_8 =
            new VulkanPNextStruct(VkPhysicalDeviceShaderFloat8FeaturesEXT.class);
    private static final VulkanPNextStruct SHADER_IMAGE_ATOMIC_INT_64 =
            new VulkanPNextStruct(VkPhysicalDeviceShaderImageAtomicInt64FeaturesEXT.class);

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
                            "shaderStorageImageExtendedFormats",
                            // What NVIDIA's RTXDI notes about a path, see restir_pt_paths.hlsli.
                            "shaderInt16"),
                    features(VulkanFeatureSets.VK12_FEATURES_STRUCT, "shaderFloat16",
                            "bufferDeviceAddress", "scalarBlockLayout", "descriptorIndexing", "runtimeDescriptorArray",
                            "shaderSampledImageArrayNonUniformIndexing", "descriptorBindingPartiallyBound",
                            "descriptorBindingVariableDescriptorCount",
                            "descriptorBindingSampledImageUpdateAfterBind"),
                    features(MAINTENANCE_5, "maintenance5"),
                    features(HOST_IMAGE_COPY, "hostImageCopy"),
                    features(ACCELERATION_STRUCTURE, "accelerationStructure"),
                    features(RAY_QUERY, "rayQuery")
            ).flatMap(features -> features).collect(Collectors.toUnmodifiableSet())
    );

    public static final FeatureSet MEMORY_BUDGET = new FeatureSet(
            "Memory budget",
            Set.of(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME),
            Set.of()
    );

    /**
     * What the shaders of AMD's FSR 3.1 declare, upscaling and frame generation alike, beyond {@link #SUNFLOWER_RT}.
     * Any GPU that traces rays has it.
     */
    public static final FeatureSet FSR_3 = new FeatureSet(
            "FSR 3.1",
            Set.of(),
            Stream.of(
                    features(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderInt16"),
                    features(VulkanFeatureSets.VK12_FEATURES_STRUCT, "shaderFloat16"),
                    features(SUBGROUP_SIZE_CONTROL, "subgroupSizeControl", "computeFullSubgroups")
            ).flatMap(features -> features).collect(Collectors.toUnmodifiableSet())
    );

    /**
     * What the shaders of AMD's FSR 4 declare, the network that runs in 8-bit floats (see {@code FsrLibrary}). The
     * library can only use what the device was created with, and tells no other way than by failing.
     */
    public static final FeatureSet FSR_4 = new FeatureSet(
            "FSR 4",
            Set.of(
                    KHRCooperativeMatrix.VK_KHR_COOPERATIVE_MATRIX_EXTENSION_NAME,
                    EXTShaderFloat8.VK_EXT_SHADER_FLOAT8_EXTENSION_NAME,
                    KHRComputeShaderDerivatives.VK_KHR_COMPUTE_SHADER_DERIVATIVES_EXTENSION_NAME
            ),
            Stream.of(
                    features(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderInt16"),
                    features(VulkanFeatureSets.VK11_FEATURES_STRUCT,
                            "storageBuffer16BitAccess", "variablePointers", "variablePointersStorageBuffer"),
                    features(VulkanFeatureSets.VK12_FEATURES_STRUCT,
                            "shaderInt8", "shaderFloat16", "vulkanMemoryModel",
                            // With the memory model on, our own shaders need this for their atomics.
                            "vulkanMemoryModelDeviceScope"),
                    features(SUBGROUP_SIZE_CONTROL, "subgroupSizeControl"),
                    // For the pass that measures the exposure.
                    features(COMPUTE_SHADER_DERIVATIVES, "computeDerivativeGroupLinear"),
                    features(COOPERATIVE_MATRIX, "cooperativeMatrix"),
                    features(SHADER_FLOAT_8, "shaderFloat8", "shaderFloat8CooperativeMatrix")
            ).flatMap(features -> features).collect(Collectors.toUnmodifiableSet())
    );

    /**
     * What the libraries that run FSR 4 on Linux need besides, for its upscaler and its frame generation: AMD's
     * networks convert between matrices with an extension of NVIDIA's that Mesa doesn't have, and
     * {@code nix/linux/fsr4_spirv.py} has them use this one for it.
     */
    public static final FeatureSet FSR_4_ON_LINUX = new FeatureSet("FSR 4 on Linux", List.of(
            // Vulkan forbids the extension on a device without the cooperative matrices that it adds to.
            FSR_4,
            new FeatureSet(
                    "Cooperative matrix conversions",
                    Set.of(EXTCooperativeMatrixMaintenance1.VK_EXT_COOPERATIVE_MATRIX_MAINTENANCE_1_EXTENSION_NAME),
                    features(COOPERATIVE_MATRIX_MAINTENANCE_1, "cooperativeMatrixConversions")
                            .collect(Collectors.toUnmodifiableSet())
            )
    ));

    /**
     * What AMD's own library for Windows declares besides: the extension that {@link #FSR_4_ON_LINUX} replaces. It
     * doesn't check for it, so a driver may take its shaders without listing this.
     */
    public static final FeatureSet FSR_4_ON_WINDOWS = new FeatureSet("FSR 4 on Windows", List.of(
            FSR_4,
            new FeatureSet(
                    "NVIDIA's cooperative matrix conversions",
                    Set.of(NVCooperativeMatrix2.VK_NV_COOPERATIVE_MATRIX_2_EXTENSION_NAME),
                    features(COOPERATIVE_MATRIX_2, "cooperativeMatrixConversions")
                            .collect(Collectors.toUnmodifiableSet())
            )
    ));

    /**
     * What the shaders of AMD's FSR frame generation declare on top of {@link #FSR_4}, whose kind of network it runs
     * too (see {@code FsrFrameGenerationLibrary}). They splat depth and motion into 64-bit texels.
     */
    public static final FeatureSet FSR_4_FRAME_GENERATION = new FeatureSet(
            "FSR 4 frame generation",
            Set.of(EXTShaderImageAtomicInt64.VK_EXT_SHADER_IMAGE_ATOMIC_INT64_EXTENSION_NAME),
            Stream.of(
                    features(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderInt64"),
                    features(SHADER_IMAGE_ATOMIC_INT_64, "shaderImageInt64Atomics")
            ).flatMap(features -> features).collect(Collectors.toUnmodifiableSet())
    );

    /**
     * What NVIDIA's NGX runs DLSS and its frame generation with: the two NVX extensions launch its kernels on our
     * command buffers, and it looks up the KHR names of two functions that are core by now. These are what the NGX SDK
     * v310.9.16 asks for ({@code NVSDK_NGX_VULKAN_RequiredExtensions}, and the strings of its DLSS-G library); NGX can
     * be asked at run time too, but only with its library loaded before vanilla creates the device. {@code Ngx} asks
     * it afterwards and logs whatever else it wants. Only NVIDIA's drivers offer the NVX extensions.
     */
    public static final FeatureSet DLSS = new FeatureSet(
            "DLSS",
            Set.of(
                    NVXBinaryImport.VK_NVX_BINARY_IMPORT_EXTENSION_NAME,
                    NVXImageViewHandle.VK_NVX_IMAGE_VIEW_HANDLE_EXTENSION_NAME,
                    KHRPushDescriptor.VK_KHR_PUSH_DESCRIPTOR_EXTENSION_NAME,
                    // Never the EXT one, which Vulkan forbids next to the core feature.
                    KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME
            ),
            Set.of()
    );

    private RayTracingFeatures() {
    }

    private static Stream<VulkanFeature> features(VulkanPNextStruct struct, String... names) {
        return Stream.of(names).map(name -> new VulkanFeature(struct, name));
    }
}
