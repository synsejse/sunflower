package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.acceleration.AccelerationStructure;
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

/** One set of descriptors per frame in flight, for what many compute shaders read. */
public final class DescriptorSets implements AutoCloseable {
    private final Gpu gpu;
    private final Binding[] bindings;
    private final long pool;
    private final long[] sets = new long[Gpu.FRAMES_IN_FLIGHT];
    final long layout;
    private boolean closed;

    public DescriptorSets(Gpu gpu, Binding... bindings) {
        this.gpu = gpu;
        this.bindings = bindings;
        this.layout = gpu.createDescriptorSetLayout(0, VK12.VK_SHADER_STAGE_COMPUTE_BIT, bindings);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(bindings.length, stack);
            for (int i = 0; i < bindings.length; i++) {
                Binding binding = bindings[i];
                poolSizes.get(i).type(binding.type()).descriptorCount(binding.count() * this.sets.length);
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

    /** {@link Binding#SAMPLED} ones are read with {@link Gpu#linearSampler}. */
    public void image(int binding, ImageView view) {
        this.image(binding, view, this.gpu.linearSampler);
    }

    /** For {@link Binding#SAMPLED} ones that need another sampler. */
    public void image(int binding, ImageView view, GpuSampler sampler) {
        this.image(binding, view, ((VulkanGpuSampler) sampler).vkSampler());
    }

    private void image(int binding, ImageView view, long sampler) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer write = this.write(stack, binding);
            write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                    .imageView(view.handle())
                    .sampler(sampler)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL));
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(), write, null);
        }
    }

    /** The first {@code count} of them, the only ones that shaders may index then. */
    public void textures(int binding, TextureArray textures, int count) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer write = this.write(stack, binding);
            write.descriptorCount(count).pImageInfo(textures.first(count));
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(), write, null);
        }
    }

    public void accelerationStructure(int binding, AccelerationStructure structure) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSetAccelerationStructureKHR handles = VkWriteDescriptorSetAccelerationStructureKHR
                    .calloc(stack)
                    .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET_ACCELERATION_STRUCTURE_KHR)
                    .pAccelerationStructures(stack.longs(structure.handle));
            VK12.vkUpdateDescriptorSets(this.gpu.vkDevice(),
                    this.write(stack, binding).pNext(handles.address()), null);
        }
    }

    private VkWriteDescriptorSet.Buffer write(MemoryStack stack, int binding) {
        this.gpu.profiler.count("scene descriptor writes", 1);
        return VkWriteDescriptorSet.calloc(1, stack).sType$Default()
                .dstSet(this.sets[this.gpu.frameSlot()])
                .dstBinding(binding)
                .descriptorType(this.bindings[binding].type())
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
