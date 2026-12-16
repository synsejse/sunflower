package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.scene.BlockEmitters;
import com.synsenetwork.sunflower.client.scene.DynamicScene;
import com.synsenetwork.sunflower.client.scene.EntityLights;
import com.synsenetwork.sunflower.client.scene.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.LightGrid;
import com.synsenetwork.sunflower.client.scene.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.WavingFoliage;
import com.synsenetwork.sunflower.client.vk.NoiseTexture;
import com.synsenetwork.sunflower.client.vk.TextureTable;
import com.synsenetwork.sunflower.client.vk.VkContext;
import com.synsenetwork.sunflower.client.vk.VkImageAlloc;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

/**
 * Traces the world into vanilla's main colour and depth targets before vanilla draws overlays, hand, and HUD.
 * Lives from client start to client stop; render thread only, except for {@link #isEnabled},
 * {@link #foliageClassifier}, {@link #materials}, and the queue in {@link #sections} and {@link #lights}.
 */
public final class SunflowerRenderer implements AutoCloseable {
    private static final long STATS_REFRESH_INTERVAL_NS = 250_000_000L;

    private static SunflowerRenderer instance;

    private final VkContext ctx = new VkContext();
    private final SectionBlasManager sections = new SectionBlasManager(this.ctx);
    private final FoliageClassifier foliageClassifier = new FoliageClassifier();
    private final WavingFoliage foliage = new WavingFoliage(this.ctx);
    private final TextureTable textures = new TextureTable(this.ctx);
    private final MaterialClassifier materials = new MaterialClassifier();
    private final DynamicScene dynamic = new DynamicScene(this.ctx, this.textures, this.materials);
    private final TlasBuilder tlas = new TlasBuilder(this.ctx);
    private final BlockEmitters blockEmitters = new BlockEmitters();
    private final EntityLights entityLights = new EntityLights(this.blockEmitters);
    private final LightGrid lights = new LightGrid(this.ctx, this.blockEmitters, this.entityLights);
    private final NoiseTexture noise = new NoiseTexture(this.ctx, NoiseTexture.NOISE);
    private final NoiseTexture waves = new NoiseTexture(this.ctx, NoiseTexture.WAVES);
    private final FrameUniforms uniforms = new FrameUniforms(this.ctx, this.lights);
    private final FrameTargets targets = new FrameTargets(this.ctx);
    private final WeatherColumns weather = new WeatherColumns(this.ctx, this.textures);
    private final SceneEffects effects = new SceneEffects(this.ctx, this.textures, this.entityLights);
    private final SceneBindings sceneBindings = new SceneBindings(
            this.ctx, this.uniforms, this.tlas, this.textures, this.lights, this.noise, this.waves, this.effects);
    private final FrameWarp frameWarp = new FrameWarp(this.ctx);
    private final Matrix4f projection = new Matrix4f();

    private volatile boolean enabled = SunflowerConfig.HANDLER.instance().enabled;
    private RenderPasses passes = new RenderPasses(this.ctx, this.sceneBindings);
    /** As it was traced. {@code null} if there is none that the next frame could compare to. */
    private @Nullable Picture previousPicture;
    private int frame;
    private boolean closed;
    private RendererStats cachedStats;
    private long lastStatsUpdateNs;

    private SunflowerRenderer() {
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

    /** Which blocks are foliage. Safe to call from any thread. */
    public FoliageClassifier foliageClassifier() {
        return this.foliageClassifier;
    }

    public LightGrid lights() {
        return this.lights;
    }

    /** The lights of entities and explosions. Render thread only. */
    public EntityLights entityLights() {
        return this.entityLights;
    }

    /** Its blocks are safe to look up from any thread. */
    public MaterialClassifier materials() {
        return this.materials;
    }

    /** Render thread only. */
    public FrameWarp frameWarp() {
        return this.frameWarp;
    }

    /** Returns a snapshot of GPU VRAM and Sunflower buffer stats, refreshed at most every 250 ms. */
    public RendererStats stats() {
        long now = System.nanoTime();
        if (this.cachedStats != null && now - this.lastStatsUpdateNs < STATS_REFRESH_INTERVAL_NS) {
            return this.cachedStats;
        }

        this.cachedStats = new RendererStats(
                this.ctx.queryVramStats(),
                this.enabled,
                this.sections.stats(),
                this.foliage.stats(),
                this.dynamic.stats(),
                this.tlas.stats(),
                this.lights.stats(),
                this.targets.imageBytes() + this.passes.post.imageBytes() + this.passes.warp.imageBytes(),
                this.targets.reservoirBytes(),
                this.uniforms.sizeBytes(),
                this.frameWarp.stats());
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

    /**
     * Takes the outline of the targeted block out of vanilla's hands if the settings ask for another look.
     *
     * @return whether vanilla must not draw it
     */
    public boolean takeSelectionOutline(LevelRenderState state) {
        var outline = state.blockOutlineRenderState;
        SelectionOutlineStyle style = SunflowerConfig.HANDLER.instance().selectionOutline;
        // Who needs high contrast gets vanilla's outline for that, whatever the style.
        if (outline == null || outline.highContrast() || style == null || style == SelectionOutlineStyle.DEFAULT) {
            return false;
        }

        if (style != SelectionOutlineStyle.OFF) {
            this.passes.selectionOutline.capture(outline, state.cameraRenderState.pos);
        }
        return true;
    }

    public void releaseScene() {
        this.sections.clear();
        this.foliage.clear();
        this.lights.clear();
        this.entityLights.clear();
        this.resetHistory();
    }

    /**
     * Keeps the next frame from being compared to the last one, which showed another world. Both parts hold positions
     * relative to the previous camera, so neither may forget it without the other.
     */
    public void resetHistory() {
        this.dynamic.clear();
        this.uniforms.resetHistory();
        this.previousPicture = null;
    }

    public void setProjection(Matrix4fc projection) {
        this.projection.set(projection);
    }

    /** Switches between ray tracing and vanilla, persisting the choice and remeshing terrain. */
    public void toggle(Minecraft minecraft) {
        SunflowerConfig.HANDLER.instance().enabled = !this.enabled;
        SunflowerConfig.HANDLER.save();
        this.applyConfig(minecraft);
    }

    /** Applies config changes that affect terrain meshing or scene state. */
    public void applyConfig(Minecraft minecraft) {
        boolean desired = SunflowerConfig.HANDLER.instance().enabled;
        if (desired == this.enabled) {
            return;
        }

        this.releaseScene();
        this.enabled = desired;
        if (minecraft.levelExtractor != null) {
            minecraft.levelExtractor.allChanged();
        }
    }

    /** Switches the frame warp, persisting the choice. Returns whether it is on now. */
    public boolean toggleFrameWarp() {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        config.frameWarp = !config.frameWarp;
        SunflowerConfig.HANDLER.save();
        return config.frameWarp;
    }

    /** Picks up recompiled shaders from disk, keeping the current pipelines if loading fails. */
    public boolean reloadShaders() {
        RenderPasses reloaded;
        try {
            reloaded = new RenderPasses(this.ctx, this.sceneBindings);
        } catch (RuntimeException e) {
            Sunflower.LOGGER.error("Keeping the current shaders", e);
            return false;
        }

        this.passes.close();
        this.passes = reloaded;
        return true;
    }

    /** Traces the frame outside any render pass once vanilla has cleared its main target. */
    public void render(RenderTarget target, LevelRenderState state) {
        if (!this.isActive()) {
            return;
        }

        this.frame = (this.frame + 1) % VkContext.FRAMES_IN_FLIGHT;
        boolean imagesAreNew = this.targets.beginFrame(target.width, target.height);
        if (this.passes.post.beginFrame(target.width, target.height) || imagesAreNew) {
            this.previousPicture = null;
        }

        var minecraft = Minecraft.getInstance();
        float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        this.lights.update(minecraft.player, partialTicks, state.cameraRenderState.pos, this.frame);
        if (SunflowerConfig.HANDLER.instance().entityDynamicLights) {
            this.entityLights.update(minecraft.level, partialTicks, state.cameraRenderState.pos);
        } else {
            this.entityLights.clear();
        }
        this.effects.write(this.frame, state.cameraRenderState.pos);
        FrameView view = this.uniforms.write(this.frame, this.projection, state, this.targets, imagesAreNew);
        this.weather.write(this.frame, state);

        // Debug views skip post-processing and the warp, so that they show exact values.
        DebugView debugView = SunflowerConfig.HANDLER.instance().debugView;
        boolean showsDebugView = debugView != null && debugView != DebugView.NONE;
        var traced = new Picture(showsDebugView ? this.targets.image(Target.DEBUG) : this.passes.post.display(),
                this.targets.image(Target.DEPTH), view.camera());
        boolean warps = this.frameWarp.begin(state.cameraRenderState, showsDebugView);

        this.ctx.runTransient(cb -> {
            this.ctx.profiler.begin(cb, this.frame);
            var camera = state.cameraRenderState.pos;
            this.sections.update(cb, camera);
            this.foliage.update(cb, this.passes.wavingUpdate, this.sections, view.wind(), camera);
            this.dynamic.build(cb, this.frame);
            this.ctx.memoryBarrier(cb);
            this.tlas.build(cb, this.frame, this.sections, this.foliage, this.dynamic, camera);
            this.sceneBindings.write(this.frame, this.targets);
            this.passes.skyPalette.descriptors.buffer(this.frame, 0, this.sceneBindings.skyPalette);
            this.passes.skyPalette.dispatch(cb, this.frame, 1, 1);
            // Not computeBarrier: the TLAS has been built too, and shaders read the palette as a uniform buffer.
            this.ctx.memoryBarrier(cb);
            this.ctx.profiler.mark(cb, "acceleration structures");

            this.recordLight(cb, view);
            this.passes.composite.record(cb, this.frame, this.targets, this.weather);

            if (!showsDebugView) {
                this.ctx.computeBarrier(cb);
                this.passes.post.record(cb, this.frame, this.targets);
            }
            if (!warps) {
                this.show(cb, target, traced);
            }
        });

        if (warps) {
            this.warpAndShow(target, traced, state);
        }
        this.previousPicture = showsDebugView ? null : traced;
    }

    /** Waits for the GPU, then shows the traced picture as the camera sees it after all mouse movement until now. */
    private void warpAndShow(RenderTarget target, Picture traced, LevelRenderState state) {
        this.passes.warp.resize(target.width, target.height);
        CameraView turned = this.frameWarp.latch(traced.view(), state.cameraRenderState);

        this.ctx.runTransient(cb -> {
            // The GPU has nothing to do in between, unlike with a queue of frames.
            this.ctx.profiler.mark(cb, "idle for late latch");
            if (turned == traced.view()) {
                this.show(cb, target, traced);
                return;
            }

            boolean tintsEdges = SunflowerConfig.HANDLER.instance().frameWarpDebug;
            this.show(cb, target, this.passes.warp.record(
                    cb, this.frame, traced, this.previousPicture, turned, tintsEdges));
        });
    }

    /** Puts a picture and its depth where vanilla draws everything else on top. */
    private void show(VkCommandBuffer cb, RenderTarget target, Picture picture) {
        long targetColor = ((VulkanGpuTextureView) target.getColorTextureView()).vkImageView();
        long targetDepth = ((VulkanGpuTextureView) target.getDepthTextureView()).vkImageView();

        this.ctx.memoryBarrier(cb);
        this.copyColor(cb, picture.color(), ((VulkanGpuTexture) target.getColorTexture()).vkImage());
        this.passes.depthWriter.write(cb, this.frame, picture.depth(), targetDepth);
        this.passes.selectionOutline.write(cb, this.frame, picture.color(), targetColor, targetDepth,
                picture.view().worldToClip(), picture.view().camera());
    }

    /** Finds the surfaces on screen and all light on them and in the air before them, which is still noisy then. */
    private void recordLight(VkCommandBuffer cb, FrameView view) {
        var screen = this.passes.screen;
        screen.get(Shader.GBUFFER).record(cb, this.frame, this.targets);
        this.ctx.computeBarrier(cb);

        // These don't depend on each other, so the GPU may overlap them.
        screen.get(Shader.SUN_SHADOW).record(cb, this.frame, this.targets);
        screen.get(Shader.TRANSLUCENCY).record(cb, this.frame, this.targets);
        if (view.emissiveLights()) {
            screen.get(Shader.RESTIR_DI_TEMPORAL).record(cb, this.frame, this.targets);
            this.ctx.computeBarrier(cb);
            screen.get(Shader.RESTIR_DI_SPATIAL).record(cb, this.frame, this.targets);
        }
        this.ctx.computeBarrier(cb);

        // These two don't depend on each other either.
        if (view.traceIndirect()) {
            screen.get(Shader.GI_TRACE).record(cb, this.frame, this.targets);
        }
        if (view.volumetrics()) {
            screen.get(Shader.VOLUMETRIC).record(cb, this.frame, this.targets);
        }
        this.ctx.computeBarrier(cb);
    }

    private void copyColor(VkCommandBuffer cb, VkImageAlloc source, long targetImage) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var region = VkImageCopy.calloc(1, stack);
            region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.extent().set(source.width, source.height, 1);

            VK12.vkCmdCopyImage(cb, source.handle, VK12.VK_IMAGE_LAYOUT_GENERAL,
                    targetImage, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.sections.close();
        this.foliage.close();
        this.dynamic.close();
        this.tlas.close();
        this.passes.close();
        this.sceneBindings.close();
        this.lights.close();
        this.effects.close();
        this.targets.close();
        this.weather.close();
        this.frameWarp.close();
        this.uniforms.close();
        this.textures.close();
        this.noise.close();
        this.waves.close();
        this.ctx.profiler.close();
    }
}
