package com.synsenetwork.sunflower.client.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBindingFlagsCreateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

/** One descriptor set per frame in flight; binding {@code i} is the {@code i}th of the given bindings. */
public final class DescriptorSets implements AutoCloseable {
    /** An array ({@code count > 1}) is partially bound: the shader may only index descriptors that were written. */
    public record Binding(int type, int count) {
        public static Binding single(int type) {
            return new Binding(type, 1);
        }

        public static Binding array(int type, int count) {
            return new Binding(type, count);
        }
    }

    private final VkContext ctx;
    private final Binding[] bindings;
    private final long pool;
    private final long[] sets = new long[VkContext.FRAMES_IN_FLIGHT];
    final long layout;
    private boolean closed;

    public DescriptorSets(VkContext ctx, int stages, Binding... bindings) {
        this.ctx = ctx;
        this.bindings = bindings;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var layoutBindings = VkDescriptorSetLayoutBinding.calloc(bindings.length, stack);
            var poolSizes = VkDescriptorPoolSize.calloc(bindings.length, stack);
            IntBuffer bindingFlags = stack.callocInt(bindings.length);
            for (int i = 0; i < bindings.length; i++) {
                Binding binding = bindings[i];
                layoutBindings.get(i)
                        .binding(i)
                        .descriptorType(binding.type)
                        .descriptorCount(binding.count)
                        .stageFlags(stages);
                poolSizes.get(i).type(binding.type).descriptorCount(binding.count * this.sets.length);
                bindingFlags.put(i, binding.count > 1 ? VK12.VK_DESCRIPTOR_BINDING_PARTIALLY_BOUND_BIT : 0);
            }
            var flagsInfo = VkDescriptorSetLayoutBindingFlagsCreateInfo.calloc(stack).sType$Default()
                    .bindingCount(bindings.length)
                    .pBindingFlags(bindingFlags);

            LongBuffer pLong = stack.mallocLong(1);
            ctx.check(VK12.vkCreateDescriptorSetLayout(ctx.vkDevice(),
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                            .pNext(flagsInfo)
                            .pBindings(layoutBindings), null, pLong),
                    "Failed to create descriptor set layout");
            this.layout = pLong.get(0);

            ctx.check(VK12.vkCreateDescriptorPool(ctx.vkDevice(),
                    VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                            .maxSets(this.sets.length)
                            .pPoolSizes(poolSizes), null, pLong),
                    "Failed to create descriptor pool");
            this.pool = pLong.get(0);

            LongBuffer layouts = stack.mallocLong(this.sets.length);
            for (int i = 0; i < this.sets.length; i++) {
                layouts.put(i, this.layout);
            }

            LongBuffer pSets = stack.mallocLong(this.sets.length);
            ctx.check(VK12.vkAllocateDescriptorSets(ctx.vkDevice(),
                    VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(this.pool).pSetLayouts(layouts),
                    pSets), "Failed to allocate descriptor sets");
            pSets.get(this.sets);
        }
    }

    long set(int frame) {
        return this.sets[frame];
    }

    public void buffer(int frame, int binding, VkBufferAlloc buffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var write = this.write(stack, frame, binding);
            write.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(buffer.handle)
                    .range(VK12.VK_WHOLE_SIZE));
            VK12.vkUpdateDescriptorSets(this.ctx.vkDevice(), write, null);
        }
    }

    /** {@code sampler} is 0 for storage and sampled images without a combined sampler. */
    public void image(int frame, int binding, long view, long sampler) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var write = this.write(stack, frame, binding);
            write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                    .imageView(view)
                    .sampler(sampler)
                    .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL));
            VK12.vkUpdateDescriptorSets(this.ctx.vkDevice(), write, null);
        }
    }

    /** Writes elements {@code 0..count-1} of a combined image sampler array. */
    public void images(int frame, int binding, long[] views, long[] samplers, int count) {
        try (MemoryStack stack = MemoryStack.stackPush();
             var images = VkDescriptorImageInfo.calloc(count)) {
            for (int i = 0; i < count; i++) {
                images.get(i).imageView(views[i]).sampler(samplers[i]).imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
            }

            var write = this.write(stack, frame, binding);
            write.descriptorCount(count).pImageInfo(images);
            VK12.vkUpdateDescriptorSets(this.ctx.vkDevice(), write, null);
        }
    }

    public void accelerationStructure(int frame, int binding, long accelerationStructure) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var structure = VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                    .sType(KHRAccelerationStructure.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET_ACCELERATION_STRUCTURE_KHR)
                    .pAccelerationStructures(stack.longs(accelerationStructure));
            VK12.vkUpdateDescriptorSets(this.ctx.vkDevice(),
                    this.write(stack, frame, binding).pNext(structure.address()), null);
        }
    }

    private VkWriteDescriptorSet.Buffer write(MemoryStack stack, int frame, int binding) {
        return VkWriteDescriptorSet.calloc(1, stack).sType$Default()
                .dstSet(this.sets[frame])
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
        this.ctx.queueForDestroy(() -> {
            VK12.vkDestroyDescriptorPool(this.ctx.vkDevice(), this.pool, null);
            VK12.vkDestroyDescriptorSetLayout(this.ctx.vkDevice(), this.layout, null);
        });
    }
}
