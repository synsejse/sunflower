package com.synsenetwork.sunflower.client.nrd;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ShaderCode;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Runs one of NRD's denoisers: owns its pipelines, the images it keeps and its constants. Their only descriptor set
 * has room for what any dispatch binds, and is pushed. Render thread only.
 */
public final class NrdDenoiser implements AutoCloseable {
    private static final int IMAGE_USAGE = VK14.VK_IMAGE_USAGE_STORAGE_BIT | VK14.VK_IMAGE_USAGE_SAMPLED_BIT;
    /** The most that a device may ask for. */
    private static final int CONSTANTS_ALIGNMENT = 256;
    /** What every device with Vulkan 1.4 can push. */
    private static final int MAX_PUSH_DESCRIPTORS = 32;
    /** {@code nrd::Sampler::NEAREST_CLAMP}; the only other one is {@code LINEAR_CLAMP}. */
    private static final int SAMPLER_NEAREST = 0;

    private final SunflowerVulkanContext ctx;
    private final NrdInstance instance;
    private final NrdLibrary.BindingOffsets bindings;
    private final long[] samplers;
    private final long setLayout;
    private final long pipelineLayout;
    private final long[] pipelines;
    private final int constantsStride;
    /** A slice for each dispatch of each frame in flight. */
    private final SunflowerBuffer constants;
    private final List<SunflowerImage> permanentPool = new ArrayList<>();
    private final List<SunflowerImage> transientPool = new ArrayList<>();
    private int width;
    private int height;
    private boolean closed;

    public NrdDenoiser(SunflowerVulkanContext ctx, NrdLibrary library, NrdMethod method) {
        this.ctx = ctx;
        this.instance = new NrdInstance(library, method);
        this.bindings = library.bindingOffsets;

        this.samplers = new long[this.instance.samplers.length];
        for (int i = 0; i < this.samplers.length; i++) {
            this.samplers[i] = this.createSampler(this.instance.samplers[i] == SAMPLER_NEAREST
                    ? VK14.VK_FILTER_NEAREST
                    : VK14.VK_FILTER_LINEAR);
        }
        this.setLayout = this.createSetLayout();
        this.pipelineLayout = ctx.createPipelineLayout(
                method.name(), VK14.VK_SHADER_STAGE_COMPUTE_BIT, 0, this.setLayout);
        this.pipelines = this.instance.pipelines.stream().mapToLong(pipeline -> {
            try (ShaderCode code = new ShaderCode(pipeline.spirv().toArray(ValueLayout.JAVA_BYTE))) {
                return ctx.createComputePipeline(pipeline.name(), code, this.pipelineLayout);
            }
        }).toArray();

        this.constantsStride = (this.instance.maxConstantBytes + CONSTANTS_ALIGNMENT - 1) & -CONSTANTS_ALIGNMENT;
        this.constants = SunflowerBuffer.hostVisible(ctx, "NRD constants",
                (long) this.constantsStride * this.instance.maxDispatches * SunflowerVulkanContext.FRAMES_IN_FLIGHT,
                VK14.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
    }

    /**
     * Sets how large the inputs and outputs are. Allocates images, so it has to come before the frame's command buffer.
     *
     * @return whether the images are new, in which case {@link #record} has to restart
     */
    public boolean resize(int newWidth, int newHeight) {
        if (this.width == newWidth && this.height == newHeight) {
            return false;
        }

        this.releaseImages();
        this.width = newWidth;
        this.height = newHeight;
        this.allocatePool(this.permanentPool, this.instance.permanentPool, "NRD permanent ");
        this.allocatePool(this.transientPool, this.instance.transientPool, "NRD transient ");
        return true;
    }

    /**
     * Borrows this frame's commands until the next query on this instance.
     *
     * @param frame  the frame in flight
     * @param images every input and output that the method has, all in {@code VK_IMAGE_LAYOUT_GENERAL}. Nothing else
     *               may write the outputs meanwhile, which also hold what is in between
     */
    public Commands commands(int frame, NrdFrame nrdFrame, NrdSettings settings,
                             Map<NrdResource, SunflowerImage> images) {
        return new Commands(frame, this.instance.dispatches(nrdFrame, settings, this.width, this.height), images);
    }

    /** Dispatches in NRD order. Only consecutive dispatches of the same instance need a barrier between them. */
    public final class Commands {
        private final int frame;
        private final NrdLibrary.Dispatches dispatches;
        private final Map<NrdResource, SunflowerImage> images;
        private final MemorySegment mapped = MemorySegment.ofBuffer(NrdDenoiser.this.constants.mapped());
        private long constantsOffset;

        private Commands(int frame, NrdLibrary.Dispatches dispatches, Map<NrdResource, SunflowerImage> images) {
            this.frame = frame;
            this.dispatches = dispatches;
            this.images = images;
        }

        public int count() {
            return this.dispatches.count();
        }

        /** In increasing order, as some constants come from the preceding dispatch. */
        public void record(VkCommandBuffer cb, int index) {
            NrdDenoiser owner = NrdDenoiser.this;
            NrdInstance.Dispatch dispatch = owner.instance.dispatch(this.dispatches, index);
            if (index == 0 || !dispatch.reuseConstants()) {
                this.constantsOffset = ((long) this.frame * owner.instance.maxDispatches + index)
                        * owner.constantsStride;
                this.mapped.asSlice(this.constantsOffset).copyFrom(dispatch.constants());
            }

            VK14.vkCmdBindPipeline(
                    cb, VK14.VK_PIPELINE_BIND_POINT_COMPUTE, owner.pipelines[dispatch.pipeline()]);
            owner.pushDescriptors(cb, dispatch, this.constantsOffset, this.images);
            VK14.vkCmdDispatch(cb, dispatch.groupsX(), dispatch.groupsY(), 1);
        }
    }

    /** The memory of the images. The constants are among the context's {@code mappedBuffers}. */
    public long sizeBytes() {
        return Stream.concat(this.permanentPool.stream(), this.transientPool.stream())
                .mapToLong(image -> image.sizeBytes).sum();
    }

    private void pushDescriptors(VkCommandBuffer cb, NrdInstance.Dispatch dispatch, long constantsOffset,
                                 Map<NrdResource, SunflowerImage> images) {
        int textureBinding = this.bindings.textures();
        int storageBinding = this.bindings.storageTextures();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(dispatch.resourceCount() + 1, stack);
            for (int i = 0; i < dispatch.resourceCount(); i++) {
                NrdResource type = dispatch.type(i);
                SunflowerImage image = switch (type) {
                    case PERMANENT_POOL -> this.permanentPool.get(dispatch.poolIndex(i));
                    case TRANSIENT_POOL -> this.transientPool.get(dispatch.poolIndex(i));
                    default -> images.get(type);
                };
                if (image == null) {
                    throw new IllegalArgumentException("NRD needs " + type);
                }

                writes.get(i).sType$Default()
                        .dstBinding(dispatch.isStorage(i) ? storageBinding++ : textureBinding++)
                        .descriptorType(dispatch.isStorage(i)
                                ? VK14.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
                                : VK14.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)
                        .descriptorCount(1)
                        .pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                                .imageView(image.view)
                                .imageLayout(VK14.VK_IMAGE_LAYOUT_GENERAL));
            }
            writes.get(dispatch.resourceCount()).sType$Default()
                    .dstBinding(this.bindings.constants())
                    .descriptorType(VK14.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1)
                    .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack)
                            .buffer(this.constants.handle)
                            .offset(constantsOffset)
                            .range(this.instance.maxConstantBytes));
            VK14.vkCmdPushDescriptorSet(
                    cb, VK14.VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelineLayout, 0, writes);
        }
    }

    private long createSampler(int filter) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(filter)
                    .minFilter(filter)
                    .addressModeU(VK14.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK14.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK14.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);

            LongBuffer pSampler = stack.mallocLong(1);
            this.ctx.check(VK14.vkCreateSampler(this.ctx.vkDevice(), info, null, pSampler),
                    "Failed to create NRD's sampler");
            return pSampler.get(0);
        }
    }

    private long createSetLayout() {
        int textureCount = this.instance.maxTextures;
        int storageCount = this.instance.maxStorageTextures;
        int count = textureCount + storageCount + this.samplers.length + 1;
        if (count > MAX_PUSH_DESCRIPTORS) {
            throw new IllegalStateException("NRD needs " + count + " descriptors at once");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer layoutBindings = VkDescriptorSetLayoutBinding.calloc(count, stack);
            for (int i = 0; i < textureCount; i++) {
                layoutBindings.get()
                        .binding(this.bindings.textures() + i)
                        .descriptorType(VK14.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
            }
            for (int i = 0; i < storageCount; i++) {
                layoutBindings.get()
                        .binding(this.bindings.storageTextures() + i)
                        .descriptorType(VK14.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
            }
            for (int i = 0; i < this.samplers.length; i++) {
                layoutBindings.get()
                        .binding(this.bindings.samplers() + i)
                        .descriptorType(VK14.VK_DESCRIPTOR_TYPE_SAMPLER)
                        .pImmutableSamplers(stack.longs(this.samplers[i]));
            }
            layoutBindings.get()
                    .binding(this.bindings.constants())
                    .descriptorType(VK14.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            layoutBindings.flip();
            layoutBindings.forEach(
                    binding -> binding.descriptorCount(1).stageFlags(VK14.VK_SHADER_STAGE_COMPUTE_BIT));

            LongBuffer pLayout = stack.mallocLong(1);
            this.ctx.check(VK14.vkCreateDescriptorSetLayout(this.ctx.vkDevice(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                            .flags(VK14.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT)
                            .pBindings(layoutBindings), null, pLayout),
                    "Failed to create NRD's descriptor set layout");
            return pLayout.get(0);
        }
    }

    private void allocatePool(List<SunflowerImage> pool, List<NrdInstance.PoolTexture> textures, String label) {
        for (NrdInstance.PoolTexture texture : textures) {
            int factor = texture.downsampleFactor();
            pool.add(new SunflowerImage(this.ctx, label + pool.size(), this.vkFormat(texture.format()),
                    Math.ceilDiv(this.width, factor), Math.ceilDiv(this.height, factor), IMAGE_USAGE));
        }
    }

    /** @param format an {@code nrd::Format}, of which the methods in use need these */
    private int vkFormat(int format) {
        return switch (format) {
            case 0 -> VK14.VK_FORMAT_R8_UNORM;
            case 2 -> VK14.VK_FORMAT_R8_UINT;
            case 4 -> VK14.VK_FORMAT_R8G8_UNORM;
            case 8 -> VK14.VK_FORMAT_R8G8B8A8_UNORM;
            case 15 -> VK14.VK_FORMAT_R16_UINT;
            case 17 -> VK14.VK_FORMAT_R16_SFLOAT;
            case 27 -> VK14.VK_FORMAT_R16G16B16A16_SFLOAT;
            case 28 -> VK14.VK_FORMAT_R32_UINT;
            case 30 -> VK14.VK_FORMAT_R32_SFLOAT;
            default -> throw new IllegalStateException("NRD needs images of its format " + format);
        };
    }

    public void releaseImages() {
        this.width = 0;
        this.height = 0;
        this.permanentPool.forEach(SunflowerImage::close);
        this.transientPool.forEach(SunflowerImage::close);
        this.permanentPool.clear();
        this.transientPool.clear();
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.releaseImages();
        this.constants.close();
        this.ctx.queueForDestroy(() -> {
            VkDevice device = this.ctx.vkDevice();
            for (long pipeline : this.pipelines) {
                VK14.vkDestroyPipeline(device, pipeline, null);
            }
            VK14.vkDestroyPipelineLayout(device, this.pipelineLayout, null);
            VK14.vkDestroyDescriptorSetLayout(device, this.setLayout, null);
            for (long sampler : this.samplers) {
                VK14.vkDestroySampler(device, sampler, null);
            }
        });
        this.instance.close();
    }
}
