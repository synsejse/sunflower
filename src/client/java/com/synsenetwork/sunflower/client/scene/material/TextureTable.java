package com.synsenetwork.sunflower.client.scene.material;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.OptionalDouble;

/**
 * The textures this frame's geometry uses, bound as {@code textures[]} in {@code ray_traversal.slang} and indexed by
 * {@code GeometryRecord.textureIndex}. Vanilla may recreate a texture with the same Vulkan handle, so
 * the view and sampler objects decide when to replace its descriptor.
 */
public final class TextureTable implements AutoCloseable {
    /** Vanilla's block atlas, which all terrain samples. */
    public static final int BLOCK_ATLAS = 0;
    /** One white texel, for geometry that only has vertex colours. */
    public static final int WHITE = 1;

    /** Enough for a hall of maps, each of which has its own. */
    private static final int MAX_TEXTURES = 4096;

    /** What vanilla draws a texture with. Neither class has an {@code equals}, so this compares their identity. */
    private record Source(GpuTextureView view, GpuSampler sampler) {
    }

    private final SunflowerVulkanContext ctx;
    private final SunflowerImage white;
    private final long whiteSampler;
    /** What each slot holds, compared by identity. {@code null} for {@link #WHITE} and for unused slots. */
    private final VulkanGpuTextureView[] views;
    private final VulkanGpuSampler[] samplers;
    /** The slots of this frame's textures after {@link #WHITE}. */
    private final Object2IntOpenHashMap<Source> slots = new Object2IntOpenHashMap<>();
    /** Vanilla's own for terrain, with our setting. {@code null} before the first frame. */
    private @Nullable GpuSampler blockAtlasSampler;
    private int maxAnisotropy;
    /** The descriptors of all slots, kept between frames, as the array is too long for the stack. */
    private final VkDescriptorImageInfo.Buffer images;
    /** Changes with any descriptor of the occupied slots, see {@link #revision()}. */
    private long revision;
    /** The slots of the frame before last, whose surplus over last frame's {@link #beginFrame} lets go. */
    private int previousCount;
    private int count;
    private boolean closed;

    public TextureTable(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        int capacity = Math.min(MAX_TEXTURES, ctx.maxSampledTextures());
        this.slots.defaultReturnValue(-1);
        this.views = new VulkanGpuTextureView[capacity];
        this.samplers = new VulkanGpuSampler[capacity];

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
        this.images = VkDescriptorImageInfo.calloc(capacity);
        this.images.get(WHITE).imageView(this.white.view).sampler(this.whiteSampler)
                .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
    }

    public int capacity() {
        return this.views.length;
    }

    /** The frame builds a fresh list in draw order. Only changed slots need a new descriptor. */
    public void beginFrame(VulkanGpuTextureView blockAtlasView, int maxAnisotropy) {
        if (this.count < this.previousCount) {
            Arrays.fill(this.views, this.count, this.previousCount, null);
            Arrays.fill(this.samplers, this.count, this.previousCount, null);
        }
        this.previousCount = this.count;
        if (this.blockAtlasSampler == null || this.maxAnisotropy != maxAnisotropy) {
            this.replaceBlockAtlasSampler(maxAnisotropy);
        }
        this.set(BLOCK_ATLAS, blockAtlasView, (VulkanGpuSampler) this.blockAtlasSampler);
        this.slots.clear();
        this.count = WHITE + 1;
    }

    private void replaceBlockAtlasSampler(int maxAnisotropy) {
        if (this.blockAtlasSampler != null) {
            this.blockAtlasSampler.close();
        }
        GpuDevice device = RenderSystem.getDevice();
        // Only an edited file can be outside of this range.
        int supported = Math.clamp(maxAnisotropy, 1, device.getDeviceInfo().limits().maxAnisotropy());
        this.blockAtlasSampler = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR, FilterMode.LINEAR, supported, OptionalDouble.empty());
        this.maxAnisotropy = maxAnisotropy;
    }

    private void set(int index, VulkanGpuTextureView view, VulkanGpuSampler sampler) {
        if (this.views[index] == view && this.samplers[index] == sampler) {
            return;
        }
        this.views[index] = view;
        this.samplers[index] = sampler;
        this.images.get(index).imageView(view.vkImageView()).sampler(sampler.vkSampler())
                .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL);
        this.revision++;
    }

    /** Returns the slot of a texture for this frame, or {@link #WHITE} if there is no texture or no slot left. */
    public int register(GpuTextureView view, GpuSampler sampler) {
        if (!(view instanceof VulkanGpuTextureView vulkanView) || vulkanView.vkImageView() == VK12.VK_NULL_HANDLE
                || !(sampler instanceof VulkanGpuSampler vulkanSampler)) {
            return WHITE;
        }

        // Whatever sampler vanilla draws it with: ray hits need the one that picks between the atlas's mip levels.
        if (view == this.views[BLOCK_ATLAS]) {
            return BLOCK_ATLAS;
        }

        Source source = new Source(view, sampler);
        int known = this.slots.getInt(source);
        if (known != this.slots.defaultReturnValue()) {
            return known;
        }

        if (this.count == this.views.length) {
            return WHITE;
        }

        this.set(this.count, vulkanView, vulkanSampler);
        this.slots.put(source, this.count);
        return this.count++;
    }

    /** Loads the texture first if nothing has used it yet. */
    public int register(Identifier location) {
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(location);
        return this.register(texture.getTextureView(), texture.getSampler());
    }

    /** Dropping a suffix needs no write. Its slots cannot be sampled and get new descriptors on reuse. */
    public long revision() {
        return this.revision;
    }

    public void write(DescriptorSets descriptors, int frame, int binding) {
        descriptors.images(frame, binding, this.images.slice(0, this.count));
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.images.free();
        this.white.close();
        if (this.blockAtlasSampler != null) {
            this.blockAtlasSampler.close();
        }
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.whiteSampler, null));
    }
}
