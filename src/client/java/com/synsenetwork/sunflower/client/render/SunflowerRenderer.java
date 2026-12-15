package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.DynamicScene;
import com.synsenetwork.sunflower.client.scene.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.vk.ComputePipeline;
import com.synsenetwork.sunflower.client.vk.DepthWriter;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import com.synsenetwork.sunflower.client.vk.VkContext;
import com.synsenetwork.sunflower.client.vk.VkImageAlloc;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

/**
 * Traces the world into vanilla's main colour and depth targets before vanilla draws overlays, hand, and HUD.
 * Lives from client start to client stop; render thread only, except for {@link #isEnabled} and the queue in
 * {@link #sections}.
 */
public final class SunflowerRenderer implements AutoCloseable {
    private static final long STATS_REFRESH_INTERVAL_NS = 250_000_000L;

    private static SunflowerRenderer instance;

    private final VkContext ctx = new VkContext();
    private final SectionBlasManager sections = new SectionBlasManager(this.ctx);
    private final TextureTable textures = new TextureTable(this.ctx);
    private final DynamicScene dynamic = new DynamicScene(this.ctx, this.textures);
    private final TlasBuilder tlas = new TlasBuilder(this.ctx);
    private final FrameUniforms uniforms = new FrameUniforms(this.ctx);
    private final Matrix4f projection = new Matrix4f();

    private volatile boolean enabled = SunflowerConfig.get().enabled;
    private ComputePipeline primarySun;
    private DepthWriter depthWriter;
    private VkImageAlloc color;
    private VkImageAlloc depth;
    private int frame;
    private boolean closed;
    private RendererStats cachedStats;
    private long lastStatsUpdateNs;

    private SunflowerRenderer() {
        this.primarySun = this.createPrimarySun();
        this.depthWriter = new DepthWriter(this.ctx);
    }

    public static void start() {
        instance = new SunflowerRenderer();
    }

    /** Keeps the instance reference so late mesh workers observe {@code enabled == false} instead of NPEing. */
    public static void stop() {
        if (instance == null) {
            return;
        }

        instance.enabled = false;
        instance.close();
    }

    /** Returns the active renderer instance, or {@code null} before client startup finishes. */
    public static SunflowerRenderer instance() {
        return instance;
    }

    /** Whether sections are meshed for ray tracing. Safe to call from any thread. */
    public boolean isEnabled() {
        return this.enabled;
    }

    /** Whether this frame is traced. Yields during panorama capture because six views share one submission. */
    public boolean isActive() {
        return this.enabled && !Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState
                .cameraRenderState.isPanoramicMode;
    }

    public SectionBlasManager sections() {
        return this.sections;
    }

    /** Returns a snapshot of GPU VRAM and Sunflower buffer stats, refreshed at most every 250 ms. */
    public RendererStats stats() {
        long now = System.nanoTime();
        if (this.cachedStats != null && now - this.lastStatsUpdateNs < STATS_REFRESH_INTERVAL_NS) {
            return this.cachedStats;
        }

        long targetBytes = this.color != null ? this.color.sizeBytes + this.depth.sizeBytes : 0;
        this.cachedStats = new RendererStats(
                this.ctx.queryVramStats(),
                this.enabled,
                this.sections.stats(),
                this.dynamic.stats(),
                this.tlas.stats(),
                targetBytes,
                this.uniforms.sizeBytes());
        this.lastStatsUpdateNs = now;
        return this.cachedStats;
    }

    /** Entities, block entities, moving blocks and particles. Render thread only. */
    public DynamicScene dynamic() {
        return this.dynamic;
    }

    /**
     * Starts this frame's dynamic scene. Vanilla submits its features before any GPU work, so everything captured
     * from here on is traced by the same frame's {@link #render}.
     */
    @SuppressWarnings("deprecation") // The atlas id; vanilla's level renderer uses it too.
    public void beginCapture(LevelRenderState state) {
        var atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true);
        this.textures.beginFrame(((VulkanGpuTextureView) atlas.getTextureView()).vkImageView(),
                ((VulkanGpuSampler) sampler).vkSampler());

        this.dynamic.beginFrame(state.cameraRenderState.pos);
    }

    public void releaseScene() {
        this.sections.clear();
        this.dynamic.clear();
    }

    public void setProjection(Matrix4fc projection) {
        this.projection.set(projection);
    }

    /** Switches between ray tracing and vanilla, persisting the choice and remeshing terrain. */
    public void toggle(Minecraft minecraft) {
        SunflowerConfig config = SunflowerConfig.get();
        config.enabled = !this.enabled;
        config.save();
        this.applyConfig(minecraft);
    }

    /** Applies config changes that affect terrain meshing or scene state. */
    public void applyConfig(Minecraft minecraft) {
        boolean desired = SunflowerConfig.get().enabled;
        if (desired == this.enabled) {
            return;
        }

        this.releaseScene();
        this.enabled = desired;
        if (minecraft.levelExtractor != null) {
            minecraft.levelExtractor.allChanged();
        }
    }

    /** Picks up recompiled shaders from disk, keeping the current pipelines if loading fails. */
    public boolean reloadShaders() {
        ComputePipeline newPrimarySun;
        DepthWriter newDepthWriter;
        try {
            newPrimarySun = this.createPrimarySun();
            newDepthWriter = new DepthWriter(this.ctx);
        } catch (RuntimeException e) {
            Sunflower.LOGGER.error("Keeping the current shaders", e);
            return false;
        }

        this.primarySun.close();
        this.depthWriter.close();
        this.primarySun = newPrimarySun;
        this.depthWriter = newDepthWriter;
        return true;
    }

    /** Traces the frame outside any render pass once vanilla has cleared its main target. */
    public void render(RenderTarget target, LevelRenderState state) {
        if (!this.isActive()) {
            return;
        }

        this.frame = (this.frame + 1) % VkContext.FRAMES_IN_FLIGHT;
        this.resize(target.width, target.height);
        this.uniforms.write(this.frame, this.projection, state, target.width, target.height);

        this.ctx.runTransient(cb -> {
            var camera = state.cameraRenderState.pos;
            this.sections.update(cb, camera);
            this.dynamic.build(cb, this.frame);
            this.ctx.memoryBarrier(cb);
            this.tlas.build(cb, this.frame, this.sections, this.dynamic, camera);
            this.ctx.memoryBarrier(cb);

            this.bindResources();
            this.primarySun.dispatch(cb, this.frame, target.width, target.height);
            this.ctx.memoryBarrier(cb);

            this.copyColor(cb, ((VulkanGpuTexture) target.getColorTexture()).vkImage());
            this.depthWriter.write(cb, this.frame, this.depth,
                    ((VulkanGpuTextureView) target.getDepthTextureView()).vkImageView());
        });
    }

    private ComputePipeline createPrimarySun() {
        return new ComputePipeline(this.ctx, "primary_sun", 0,
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
                Binding.array(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, this.textures.capacity()),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
    }

    private void resize(int width, int height) {
        if (this.color != null && this.color.width == width && this.color.height == height) {
            return;
        }

        this.closeImages();
        this.color = new VkImageAlloc(this.ctx, "traced colour", VK12.VK_FORMAT_R8G8B8A8_UNORM, width, height,
                VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        this.depth = new VkImageAlloc(this.ctx, "traced depth", VK12.VK_FORMAT_R32_SFLOAT, width, height,
                VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT);
    }

    /** Rebound every frame because the TLAS, textures, or target images may have been recreated. */
    private void bindResources() {
        var descriptors = this.primarySun.descriptors;

        descriptors.buffer(this.frame, 0, this.uniforms.buffer(this.frame));
        descriptors.accelerationStructure(this.frame, 1, this.tlas.structure(this.frame));
        descriptors.buffer(this.frame, 2, this.tlas.records(this.frame));
        this.textures.write(descriptors, this.frame, 3);
        descriptors.image(this.frame, 4, this.color.view, 0);
        descriptors.image(this.frame, 5, this.depth.view, 0);
    }

    private void copyColor(VkCommandBuffer cb, long targetImage) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var region = VkImageCopy.calloc(1, stack);
            region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.extent().set(this.color.width, this.color.height, 1);

            VK12.vkCmdCopyImage(cb, this.color.handle, VK12.VK_IMAGE_LAYOUT_GENERAL,
                    targetImage, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
        }
    }

    private void closeImages() {
        if (this.color == null) {
            return;
        }

        this.color.close();
        this.depth.close();
        this.color = null;
        this.depth = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.sections.close();
        this.dynamic.close();
        this.tlas.close();
        this.primarySun.close();
        this.depthWriter.close();
        this.closeImages();
        this.uniforms.close();
        this.textures.close();
    }
}
