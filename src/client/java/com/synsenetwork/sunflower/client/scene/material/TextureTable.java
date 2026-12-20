package com.synsenetwork.sunflower.client.scene.material;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;

/**
 * The textures this frame's geometry uses, bound as {@code textures[]} in {@code ray_traversal.slang} and indexed by
 * {@code GeometryRecord.textureIndex}. It is refilled every frame because vanilla may recreate any texture.
 */
public final class TextureTable implements AutoCloseable {
    /** Vanilla's block atlas, which all terrain samples. */
    public static final int BLOCK_ATLAS = 0;
    /** One white texel, for geometry that only has vertex colours. */
    public static final int WHITE = 1;

    private static final int MAX_TEXTURES = 512;

    private final SunflowerVulkanContext ctx;
    private final SunflowerImage white;
    private final long whiteSampler;
    private final long[] views;
    private final long[] samplers;
    private int count;
    private boolean closed;

    public TextureTable(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        int capacity = Math.min(MAX_TEXTURES, ctx.maxSampledTextures());
        this.views = new long[capacity];
        this.samplers = new long[capacity];

        this.white = new SunflowerImage(ctx, "white texture", VK12.VK_FORMAT_R8G8B8A8_UNORM, 1, 1,
                VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        ctx.runTransient(cb -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkClearColorValue color = VkClearColorValue.calloc(stack)
                        .float32(0, 1).float32(1, 1).float32(2, 1).float32(3, 1);
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                        .set(VK12.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                VK12.vkCmdClearColorImage(cb, this.white.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, color, range);
            }
        });

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pSampler = stack.mallocLong(1);
            ctx.check(VK12.vkCreateSampler(ctx.vkDevice(), VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(VK12.VK_FILTER_NEAREST)
                    .minFilter(VK12.VK_FILTER_NEAREST), null, pSampler), "Failed to create white texture sampler");
            this.whiteSampler = pSampler.get(0);
        }
    }

    public int capacity() {
        return this.views.length;
    }

    /** Forgets last frame's textures and puts the block atlas and the white texture into their fixed slots. */
    public void beginFrame(long blockAtlasView, long blockAtlasSampler) {
        this.views[BLOCK_ATLAS] = blockAtlasView;
        this.samplers[BLOCK_ATLAS] = blockAtlasSampler;
        this.views[WHITE] = this.white.view;
        this.samplers[WHITE] = this.whiteSampler;
        this.count = WHITE + 1;
    }

    /** Returns the slot of a texture for this frame, or {@link #WHITE} if there is no texture or no slot left. */
    private int register(long view, long sampler) {
        if (view == VK12.VK_NULL_HANDLE) {
            return WHITE;
        }

        // Whatever sampler vanilla draws it with: ray hits need the one that picks between the atlas's mip levels.
        if (view == this.views[BLOCK_ATLAS]) {
            return BLOCK_ATLAS;
        }

        for (int i = WHITE + 1; i < this.count; i++) {
            if (this.views[i] == view && this.samplers[i] == sampler) {
                return i;
            }
        }

        if (this.count == this.views.length) {
            return WHITE;
        }

        this.views[this.count] = view;
        this.samplers[this.count] = sampler;
        return this.count++;
    }

    /** {@link #WHITE} for what isn't a texture of vanilla's Vulkan backend. */
    public int register(GpuTextureView view, GpuSampler sampler) {
        if (!(view instanceof VulkanGpuTextureView vulkanView)
                || !(sampler instanceof VulkanGpuSampler vulkanSampler)) {
            return WHITE;
        }

        return this.register(vulkanView.vkImageView(), vulkanSampler.vkSampler());
    }

    /** Loads the texture first if nothing has used it yet. */
    public int register(Identifier location) {
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(location);
        return this.register(texture.getTextureView(), texture.getSampler());
    }

    public void write(DescriptorSets descriptors, int frame, int binding) {
        descriptors.images(frame, binding, this.views, this.samplers, this.count);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.white.close();
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.whiteSampler, null));
    }
}
