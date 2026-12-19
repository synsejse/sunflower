package com.synsenetwork.sunflower.client.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.mixin.renderpearl.frontend.FrontendGpuDeviceAccessor;
import com.synsenetwork.sunflower.client.vulkan.memory.MappedBuffers;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ShaderCode;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaBudget;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBindingFlagsCreateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Vanilla's Vulkan device, with what Sunflower needs on top of it. Render thread only. */
public final class SunflowerVulkanContext {
    /** Submissions the CPU may be ahead of the GPU; per-frame resources come in this many copies. */
    public static final int FRAMES_IN_FLIGHT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT;

    /** Set in development so shader reloads pick up newly compiled files from disk before the classpath. */
    private static final String SHADER_DIR = System.getProperty("sunflower.shaderDir");
    private static final String SHADER_RESOURCE_ROOT = "/assets/sunflower/shaders/";

    private final VulkanDevice device;
    private final int scratchAlignment;
    private final int maxSampledTextures;
    private final int memoryHeapCount;
    private final boolean[] deviceLocalHeaps;
    private final long totalDeviceLocalBytes;
    private final boolean hasMemoryBudget;
    public final Barriers barriers = new Barriers();
    public final GpuProfiler profiler;
    public final MappedBuffers mappedBuffers;
    public final String apiVersion;

    public SunflowerVulkanContext() {
        this.device = (VulkanDevice) ((FrontendGpuDeviceAccessor) RenderSystem.getDevice()).sunflower$backend();
        this.hasMemoryBudget = this.vkDevice().getCapabilities().VK_EXT_memory_budget;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var accelerationStructures = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
            var properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                    .pNext(accelerationStructures.address());
            VK12.vkGetPhysicalDeviceProperties2(this.vkDevice().getPhysicalDevice(), properties);

            var memoryProperties = VkPhysicalDeviceMemoryProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceMemoryProperties(this.vkDevice().getPhysicalDevice(), memoryProperties);

            this.memoryHeapCount = memoryProperties.memoryHeapCount();
            this.deviceLocalHeaps = new boolean[this.memoryHeapCount];
            long totalLocal = 0;
            for (int i = 0; i < this.memoryHeapCount; i++) {
                var heap = memoryProperties.memoryHeaps(i);
                boolean deviceLocal = (heap.flags() & VK12.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0;
                this.deviceLocalHeaps[i] = deviceLocal;
                if (deviceLocal) {
                    totalLocal += heap.size();
                }
            }
            this.totalDeviceLocalBytes = totalLocal;

            var limits = properties.properties().limits();
            this.maxSampledTextures = this.smallestUnsigned(
                    limits.maxPerStageDescriptorSampledImages(), limits.maxDescriptorSetSampledImages(),
                    limits.maxPerStageDescriptorSamplers(), limits.maxDescriptorSetSamplers());

            this.profiler = new GpuProfiler(this, limits.timestampPeriod());
            this.mappedBuffers = new MappedBuffers(memoryProperties);
            if (this.profiler.isLogging()) {
                for (int i = 0; i < memoryProperties.memoryTypeCount(); i++) {
                    var type = memoryProperties.memoryTypes(i);
                    Sunflower.LOGGER.info("Vulkan memory type {} heap {} flags 0x{}", i, type.heapIndex(),
                            Integer.toHexString(type.propertyFlags()));
                }
            }
            this.scratchAlignment = accelerationStructures.minAccelerationStructureScratchOffsetAlignment();
            int version = properties.properties().apiVersion();
            this.apiVersion = VK12.VK_API_VERSION_MAJOR(version) + "." + VK12.VK_API_VERSION_MINOR(version)
                    + "." + VK12.VK_API_VERSION_PATCH(version);
            Sunflower.LOGGER.info("Ray tracing on {} with Vulkan {}.{}.{}: up to {} instances and {} primitives, scratch alignment {}",
                    properties.properties().deviceNameString(), VK12.VK_API_VERSION_MAJOR(version),
                    VK12.VK_API_VERSION_MINOR(version), VK12.VK_API_VERSION_PATCH(version),
                    Long.toUnsignedString(accelerationStructures.maxInstanceCount()),
                    Long.toUnsignedString(accelerationStructures.maxPrimitiveCount()),
                    this.scratchAlignment);
        }
    }

    public VkDevice vkDevice() {
        return this.device.vkDevice();
    }

    public long vma() {
        return this.device.vma();
    }

    /** Required power-of-two byte alignment for every acceleration-structure scratch address. */
    public int scratchAlignment() {
        return this.scratchAlignment;
    }

    /** How many combined image samplers one shader stage can have bound at once. */
    public int maxSampledTextures() {
        return this.maxSampledTextures;
    }

    /**
     * Rounds an unsigned size or GPU device address up to {@link #scratchAlignment()}. Uses bitmasks because bit 63 can
     * be set.
     */
    public long alignScratch(long value) {
        long alignment = this.scratchAlignment;
        return (value + alignment - 1) & -alignment;
    }

    /** An unsigned 64-bit address; it may read as negative in signed Java longs. */
    public long bufferAddress(long vkBuffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return VK12.vkGetBufferDeviceAddress(this.vkDevice(),
                    VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(vkBuffer));
        }
    }

    /** The code of {@code src/client/shaders/<name>.slang}; the caller closes it. */
    public ShaderCode loadShader(String name) {
        return new ShaderCode(this.readShaderBytes(name + ".spv"));
    }

    /** Binding {@code i} is the {@code i}th of the given ones. The caller destroys the layout. */
    public long createDescriptorSetLayout(int flags, int stages, DescriptorSets.Binding... bindings) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var layoutBindings = VkDescriptorSetLayoutBinding.calloc(bindings.length, stack);
            IntBuffer bindingFlags = stack.mallocInt(bindings.length);
            for (int i = 0; i < bindings.length; i++) {
                layoutBindings.get(i)
                        .binding(i)
                        .descriptorType(bindings[i].type())
                        .descriptorCount(bindings[i].count())
                        .stageFlags(stages);
                bindingFlags.put(i, bindings[i].count() > 1 ? VK12.VK_DESCRIPTOR_BINDING_PARTIALLY_BOUND_BIT : 0);
            }
            var flagsInfo = VkDescriptorSetLayoutBindingFlagsCreateInfo.calloc(stack).sType$Default()
                    .bindingCount(bindings.length)
                    .pBindingFlags(bindingFlags);

            LongBuffer pLayout = stack.mallocLong(1);
            this.check(VK12.vkCreateDescriptorSetLayout(this.vkDevice(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                            .pNext(flagsInfo)
                            .flags(flags)
                            .pBindings(layoutBindings), null, pLayout),
                    "Failed to create descriptor set layout");
            return pLayout.get(0);
        }
    }

    /** @param pushConstantBytes 0 for none, and at most 128, which is all that Vulkan guarantees */
    public long createPipelineLayout(String label, int stages, int pushConstantBytes, long... setLayouts) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayouts));
            if (pushConstantBytes > 0) {
                info.pPushConstantRanges(
                        VkPushConstantRange.calloc(1, stack).stageFlags(stages).size(pushConstantBytes));
            }

            LongBuffer pLayout = stack.mallocLong(1);
            this.check(VK12.vkCreatePipelineLayout(this.vkDevice(), info, null, pLayout),
                    "Failed to create pipeline layout of " + label);
            return pLayout.get(0);
        }
    }

    /** The shader's entry point is {@code main}. */
    public long createComputePipeline(String label, ShaderCode code, long layout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default().layout(layout);
            info.stage().sType$Default()
                    .stage(VK12.VK_SHADER_STAGE_COMPUTE_BIT)
                    .pName(stack.UTF8("main"));
            code.describe(info.stage());

            LongBuffer pPipeline = stack.mallocLong(1);
            this.check(VK12.vkCreateComputePipelines(this.vkDevice(), VK12.VK_NULL_HANDLE, info, null, pPipeline),
                    "Failed to create compute pipeline " + label);
            return pPipeline.get(0);
        }
    }

    /** Filters linearly, also between mip levels, and repeats the edges. The caller destroys it. */
    public long createLinearSampler(String label) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pSampler = stack.mallocLong(1);
            this.check(VK12.vkCreateSampler(this.vkDevice(), VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(VK12.VK_FILTER_LINEAR)
                    .minFilter(VK12.VK_FILTER_LINEAR)
                    .mipmapMode(VK12.VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .maxLod(VK12.VK_LOD_CLAMP_NONE), null, pSampler), "Failed to create sampler of " + label);
            return pSampler.get(0);
        }
    }

    public void queuePipelineForDestroy(long pipeline, long layout) {
        this.queueForDestroy(() -> {
            VK12.vkDestroyPipeline(this.vkDevice(), pipeline, null);
            VK12.vkDestroyPipelineLayout(this.vkDevice(), layout, null);
        });
    }

    /** Records commands into the current frame, ordered after everything vanilla recorded so far. */
    public void runTransient(Consumer<VkCommandBuffer> commands) {
        VulkanCommandEncoder encoder = this.device.createCommandEncoder();
        VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();

        commands.accept(cb);
        // Vanilla may do anything next, and the next frame may reuse what this one wrote.
        this.barriers.full(cb);

        this.check(VK12.vkEndCommandBuffer(cb), "Failed to end command buffer");
        encoder.execute(cb);
    }

    /** See {@link EarlySubmit}. */
    void submitEarly(long timelineSemaphore, long value) {
        ((EarlySubmit.Encoder) this.device.createCommandEncoder()).sunflower$submitEarly(timelineSemaphore, value);
    }
    /** Destroys a Vulkan resource once no submitted frame can still reference it. */
    public void queueForDestroy(Destroyable destroyable) {
        this.device.createCommandEncoder().queueForDestroy(destroyable);
    }

    public void check(int result, String message) {
        VulkanUtils.crashIfFailure(this.device, result, message);
    }

    /** Queries VMA heap budgets across all device-local GPU memory heaps. */
    public VramStats queryVramStats() {
        long usageBytes = 0;
        long budgetBytes = 0;
        long vmaAllocatedBytes = 0;
        long vmaBlockBytes = 0;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var budgets = VmaBudget.calloc(this.memoryHeapCount, stack);
            Vma.vmaGetHeapBudgets(this.vma(), budgets);

            for (int i = 0; i < this.memoryHeapCount; i++) {
                if (!this.deviceLocalHeaps[i]) {
                    continue;
                }

                VmaBudget heap = budgets.get(i);
                usageBytes += heap.usage();
                budgetBytes += heap.budget();
                vmaAllocatedBytes += heap.statistics().allocationBytes();
                vmaBlockBytes += heap.statistics().blockBytes();
            }
        }

        return new VramStats(usageBytes, budgetBytes, vmaAllocatedBytes, vmaBlockBytes,
                this.totalDeviceLocalBytes, this.hasMemoryBudget);
    }

    /** Names a Vulkan object for validation messages and GPU captures. */
    public void label(int objectType, long handle, String label) {
        this.device.instance().debug().setObjectName(this.vkDevice(), objectType, handle, label);
    }

    /** Drivers report "no limit" as the largest uint32, which reads as -1; the result is capped to a positive int. */
    private int smallestUnsigned(int... limits) {
        long smallest = Integer.MAX_VALUE;
        for (int limit : limits) {
            smallest = Math.min(smallest, Integer.toUnsignedLong(limit));
        }
        return (int) smallest;
    }

    private byte[] readShaderBytes(String fileName) {
        try {
            if (SHADER_DIR != null) {
                Path diskShader = Path.of(SHADER_DIR, fileName);
                if (Files.exists(diskShader)) {
                    return Files.readAllBytes(diskShader);
                }
            }

            try (InputStream in = SunflowerVulkanContext.class.getResourceAsStream(SHADER_RESOURCE_ROOT + fileName)) {
                if (in == null) {
                    throw new IOException("No compiled shader " + fileName);
                }
                return in.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
