package com.synsenetwork.sunflower.client.vulkan.pipeline;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * The images and buffers that only one pipeline uses, at most 32. They are pushed into the command buffer, so a
 * pipeline can run several times a frame with others each time, and nothing has to be kept apart between frames in
 * flight.
 */
public final class PassDescriptors implements AutoCloseable {
    private final SunflowerVulkanContext ctx;
    private final Binding[] bindings;
    /** Of the buffer or image view at each binding. */
    private final long[] handles;
    private final long[] samplers;
    final long layout;
    private boolean closed;

    PassDescriptors(SunflowerVulkanContext ctx, int stages, Binding... bindings) {
        this.ctx = ctx;
        this.bindings = bindings;
        this.handles = new long[bindings.length];
        this.samplers = new long[bindings.length];
        this.layout = ctx.createDescriptorSetLayout(
                VK14.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT, stages, bindings);
    }

    public void buffer(int binding, SunflowerBuffer buffer) {
        this.handles[binding] = buffer.handle;
    }

    /** {@code sampler} is 0 for storage and sampled images without a combined sampler. */
    public void image(int binding, long view, long sampler) {
        this.handles[binding] = view;
        this.samplers[binding] = sampler;
    }

    /** Pushes what each binding was last set to. All of them must have been set. */
    void push(VkCommandBuffer cb, int bindPoint, long pipelineLayout, int setIndex) {
        int count = this.bindings.length;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(count, stack);
            VkDescriptorBufferInfo.Buffer buffers = VkDescriptorBufferInfo.calloc(count, stack);
            VkDescriptorImageInfo.Buffer images = VkDescriptorImageInfo.calloc(count, stack);

            for (int i = 0; i < count; i++) {
                int type = this.bindings[i].type();
                VkWriteDescriptorSet write =
                        writes.get(i).sType$Default().dstBinding(i).descriptorType(type).descriptorCount(1);
                if (type == VK14.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER || type == VK14.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER) {
                    buffers.get(i).buffer(this.handles[i]).range(VK14.VK_WHOLE_SIZE);
                    write.pBufferInfo(buffers.slice(i, 1));
                } else {
                    images.get(i).imageView(this.handles[i]).sampler(this.samplers[i])
                            .imageLayout(VK14.VK_IMAGE_LAYOUT_GENERAL);
                    write.pImageInfo(images.slice(i, 1));
                }
            }
            VK14.vkCmdPushDescriptorSet(cb, bindPoint, pipelineLayout, setIndex, writes);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.ctx.queueForDestroy(() ->
                VK14.vkDestroyDescriptorSetLayout(this.ctx.vkDevice(), this.layout, null));
    }
}
