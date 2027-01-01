package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

import java.nio.LongBuffer;

/** One descriptor set per frame in flight; binding {@code i} is the {@code i}th of the given bindings. */
public final class DescriptorSets implements AutoCloseable {
    /** An array ({@code count > 1}) is partially bound: the shader may only index descriptors that were written. */
    public record Binding(int type, int count) {
        public static final Binding UNIFORMS = single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
        public static final Binding BUFFER = single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
        /** Read texel by texel. */
        public static final Binding IMAGE = single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
        /** Read between its texels, with a sampler. */
        public static final Binding SAMPLED = single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        /** Written, and read if the shader declares it so. */
        public static final Binding OUTPUT = single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);

        public static Binding single(int type) {
            return new Binding(type, 1);
        }

        public static Binding array(int type, int count) {
            return new Binding(type, count);
        }
    }

    private final Gpu gpu;
    private final Binding[] bindings;
    private final long pool;
    private final long[] sets = new long[Gpu.FRAMES_IN_FLIGHT];
    final long layout;
    private boolean closed;

    public DescriptorSets(Gpu gpu, int stages, Binding... bindings) {
        this.gpu = gpu;
        this.bindings = bindings;
        this.layout = gpu.createDescriptorSetLayout(0, stages, bindings);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(bindings.length, stack);
            for (int i = 0; i < bindings.length; i++) {
                Binding binding = bindings[i];
                poolSizes.get(i).type(binding.type).descriptorCount(binding.count * this.sets.length);
            }

            LongBuffer pLong = stack.mallocLong(1);
            gpu.check(VK12.vkCreateDescriptorPool(gpu.vkDevice(),
                    VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                            .maxSets(this.sets.length)
                            .pPoolSizes(poolSizes), null, pLong),
                    "Failed to create descriptor pool");
            this.pool = pLong.get(0);

            LongBuffer layouts = stack.mallocLong(this.sets.length);
            for (int i = 0; i < this.sets.length; i++) {
                layouts.put(i, this.layout);
            }

            VkDescriptorSetAllocateInfo allocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType$Default()
                    .descriptorPool(this.pool)
                    .pSetLayouts(layouts);
            LongBuffer pSets = stack.mallocLong(this.sets.length);
            gpu.check(VK12.vkAllocateDescriptorSets(gpu.vkDevice(), allocateInfo, pSets),
                    "Failed to allocate descriptor sets");
            pSets.get(this.sets);
        }
    }

    void bind(GpuCommands commands, long pipelineLayout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindDescriptorSets(commands.buffer, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0,
                    stack.longs(this.sets[this.gpu.frameSlot()]), null);
        }
    }

    public void buffer(int binding, SunflowerBuffer buffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer write = this.write(stack, binding);
            write.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(buffer.handle)
                    .range(VK12.VK_WHOLE_SIZE));
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(), write, null);
        }
    }

    /** {@code sampler} is 0 for storage and sampled images without a combined sampler. */
    public void image(int binding, ImageView view, long sampler) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer write = this.write(stack, binding);
            write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                    .imageView(view.handle())
                    .sampler(sampler)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL));
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(), write, null);
        }
    }

    /** Writes the occupied prefix of a combined image sampler array. */
    public void images(int binding, VkDescriptorImageInfo.Buffer images) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer write = this.write(stack, binding);
            write.descriptorCount(images.remaining()).pImageInfo(images);
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(), write, null);
        }
    }

    public void accelerationStructure(int binding, long accelerationStructure) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSetAccelerationStructureKHR structure = VkWriteDescriptorSetAccelerationStructureKHR
                    .calloc(stack)
                    .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET_ACCELERATION_STRUCTURE_KHR)
                    .pAccelerationStructures(stack.longs(accelerationStructure));
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(),
                    this.write(stack, binding).pNext(structure.address()), null);
        }
    }

    private VkWriteDescriptorSet.Buffer write(MemoryStack stack, int binding) {
        this.gpu.profiler.count("scene descriptor writes", 1);
        return VkWriteDescriptorSet.calloc(1, stack).sType$Default()
                .dstSet(this.sets[this.gpu.frameSlot()])
                .dstBinding(binding)
                .descriptorType(this.bindings[binding].type)
                .descriptorCount(1);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.gpu.queueForDestroy(() -> {
            VK12.vkDestroyDescriptorPool(this.gpu.vkDevice(), this.pool, null);
            VK12.vkDestroyDescriptorSetLayout(this.gpu.vkDevice(), this.layout, null);
        });
    }
}
