package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * The images and buffers that only one pipeline uses, at most 32. They are pushed into the command buffer, so a
 * pipeline can run several times a frame with others each time, and nothing has to be kept apart between frames in
 * flight.
 */
public final class PassDescriptors implements AutoCloseable {
    private final Gpu gpu;
    /** The driver consumes these at push time. Only the handles change between dispatches. */
    private final VkWriteDescriptorSet.Buffer writes;
    private final VkDescriptorBufferInfo.Buffer buffers;
    private final VkDescriptorImageInfo.Buffer images;
    final long layout;
    private boolean closed;

    PassDescriptors(Gpu gpu, int stages, Binding... bindings) {
        this.gpu = gpu;
        this.layout = gpu.createDescriptorSetLayout(
                VK14.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT, stages, bindings);

        this.writes = VkWriteDescriptorSet.calloc(bindings.length);
        this.buffers = VkDescriptorBufferInfo.calloc(bindings.length);
        this.images = VkDescriptorImageInfo.calloc(bindings.length);
        for (int i = 0; i < bindings.length; i++) {
            int type = bindings[i].type();
            VkWriteDescriptorSet write = this.writes.get(i).sType$Default()
                    .dstBinding(i).descriptorType(type).descriptorCount(1);
            if (type == VK14.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER || type == VK14.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER) {
                this.buffers.get(i).range(VK14.VK_WHOLE_SIZE);
                write.pBufferInfo(this.buffers.slice(i, 1));
            } else {
                this.images.get(i)
                        .imageLayout(VK14.VK_IMAGE_LAYOUT_GENERAL)
                        .sampler(bindings[i].equals(Binding.SAMPLED) ? gpu.linearSampler : VK14.VK_NULL_HANDLE);
                write.pImageInfo(this.images.slice(i, 1));
            }
        }
    }

    public void buffer(int binding, SunflowerBuffer buffer) {
        this.buffers.position(binding).buffer(buffer.handle);
    }

    /** {@link Binding#SAMPLED} ones are read with {@link Gpu#linearSampler}. */
    public void image(int binding, SunflowerImage image) {
        this.image(binding, image.view);
    }

    public void image(int binding, ImageView view) {
        this.images.position(binding).imageView(view.handle());
    }

    /** For {@link Binding#SAMPLED} ones that need another sampler. */
    public void image(int binding, ImageView view, GpuSampler sampler) {
        this.images.position(binding).imageView(view.handle()).sampler(((VulkanGpuSampler) sampler).vkSampler());
    }

    /** Pushes what each binding was last set to. All of them must have been set. */
    void push(GpuCommands commands, int bindPoint, long pipelineLayout, int setIndex) {
        VK14.vkCmdPushDescriptorSet(commands.buffer, bindPoint, pipelineLayout, setIndex, this.writes);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.writes.free();
        this.buffers.free();
        this.images.free();
        this.gpu.queueForDestroy(() ->
                VK14.vkDestroyDescriptorSetLayout(this.gpu.vkDevice(), this.layout, null));
    }
}
