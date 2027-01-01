package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorImageInfo;

/** What {@link Binding#textures} points to. Kept between frames, as it is too long for the stack. */
public final class TextureArray implements AutoCloseable {
    private final VkDescriptorImageInfo.Buffer images;
    private boolean closed;

    public TextureArray(int capacity) {
        this.images = VkDescriptorImageInfo.calloc(capacity);
    }

    /** Shaders see it once {@link DescriptorSets#textures} has written it. */
    public void set(int index, ImageView texture, GpuSampler sampler) {
        this.images.get(index)
                .imageView(texture.handle())
                .sampler(((VulkanGpuSampler) sampler).vkSampler())
                .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
    }

    VkDescriptorImageInfo.Buffer first(int count) {
        return this.images.slice(0, count);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.images.free();
    }
}
