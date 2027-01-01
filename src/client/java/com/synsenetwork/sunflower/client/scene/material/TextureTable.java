package com.synsenetwork.sunflower.client.scene.material;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.gpu.pipeline.TextureArray;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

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
    /** Of terrain textures seen at an angle. With fewer samples, a GeForce RTX 5080 was no faster. */
    private static final int MAX_ANISOTROPY = 16;

    /** What vanilla draws a texture with. Neither class has an {@code equals}, so this compares their identity. */
    private record Source(GpuTextureView view, GpuSampler sampler) {
    }

    private final SunflowerImage white;
    /** What each slot holds, compared by identity. {@code null} for {@link #WHITE} and for unused slots. */
    private final @Nullable GpuTextureView[] views;
    private final @Nullable GpuSampler[] samplers;
    /** The slots of this frame's textures after {@link #WHITE}. */
    private final Object2IntOpenHashMap<Source> slots = new Object2IntOpenHashMap<>();
    /** Vanilla's own for terrain, but anisotropic. {@code null} before the first frame. */
    private @Nullable GpuSampler blockAtlasSampler;
    private final TextureArray textures;
    /** Changes with any descriptor of the occupied slots, see {@link #revision()}. */
    private long revision;
    /** The slots of the frame before last, whose surplus over last frame's {@link #beginFrame} lets go. */
    private int previousCount;
    private int count;
    private boolean closed;

    public TextureTable(Gpu gpu) {
        int capacity = Math.min(MAX_TEXTURES, gpu.maxSampledTextures());
        this.slots.defaultReturnValue(-1);
        this.views = new GpuTextureView[capacity];
        this.samplers = new GpuSampler[capacity];

        this.white = new SunflowerImage(gpu, "white texture", PixelFormat.RGBA8, 1, 1, ImageUse.COPY_TARGET);
        gpu.record(commands -> commands.clear(this.white, 1, 1, 1, 1));

        this.textures = new TextureArray(capacity);
        this.textures.set(
                WHITE, this.white.view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
    }

    public int capacity() {
        return this.views.length;
    }

    /** The frame builds a fresh list in draw order. Only changed slots need a new descriptor. */
    public void beginFrame(GpuTextureView blockAtlasView) {
        if (this.count < this.previousCount) {
            Arrays.fill(this.views, this.count, this.previousCount, null);
            Arrays.fill(this.samplers, this.count, this.previousCount, null);
        }
        this.previousCount = this.count;
        if (this.blockAtlasSampler == null) {
            this.blockAtlasSampler = this.createBlockAtlasSampler();
        }
        this.set(BLOCK_ATLAS, blockAtlasView, this.blockAtlasSampler);
        this.slots.clear();
        this.count = WHITE + 1;
    }

    private GpuSampler createBlockAtlasSampler() {
        GpuDevice device = RenderSystem.getDevice();
        int anisotropy = Math.min(MAX_ANISOTROPY, device.getDeviceInfo().limits().maxAnisotropy());
        return device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR,
                FilterMode.LINEAR, anisotropy, OptionalDouble.empty());
    }

    private void set(int index, GpuTextureView view, GpuSampler sampler) {
        if (this.views[index] == view && this.samplers[index] == sampler) {
            return;
        }
        this.views[index] = view;
        this.samplers[index] = sampler;
        this.textures.set(index, ImageView.of(view), sampler);
        this.revision++;
    }

    /** Returns the slot of a texture for this frame, or {@link #WHITE} if there is no texture or no slot left. */
    public int register(@Nullable GpuTextureView view, @Nullable GpuSampler sampler) {
        if (view == null || sampler == null) {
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

        this.set(this.count, view, sampler);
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

    public void write(DescriptorSets descriptors, int binding) {
        descriptors.textures(binding, this.textures, this.count);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.textures.close();
        this.white.close();
        if (this.blockAtlasSampler != null) {
            this.blockAtlasSampler.close();
        }
    }
}
