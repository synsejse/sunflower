package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.loading.ShaderPreparation;
import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.render.environment.NoiseTexture;
import com.synsenetwork.sunflower.client.render.environment.WeatherColumns;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.render.frame.SceneEffects;
import com.synsenetwork.sunflower.client.render.framegen.FrameGenerator;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.render.framegen.GenerationInputsPass;
import com.synsenetwork.sunflower.client.render.hdr.HdrOutput;
import com.synsenetwork.sunflower.client.render.lighting.FrameDenoisers;
import com.synsenetwork.sunflower.client.render.lighting.RadianceCache;
import com.synsenetwork.sunflower.client.render.upscale.Upscaler;
import com.synsenetwork.sunflower.client.render.warp.FrameWarp;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.dynamic.HandArea;
import com.synsenetwork.sunflower.client.scene.dynamic.HandPlacement;
import com.synsenetwork.sunflower.client.scene.dynamic.HandSubmitter;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.light.BlockEmitters;
import com.synsenetwork.sunflower.client.scene.light.EntityLights;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionUpload;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Traces the world into vanilla's main colour and depth targets before vanilla draws overlays, hand, and HUD.
 * Lives from client start to client stop; render thread only, except for {@link #isEnabled},
 * {@link #foliageClassifier}, {@link #materials}, and the queue in {@link #sections} and {@link #lights}.
 */
public final class SunflowerRenderer implements AutoCloseable {
    private static final long STATS_REFRESH_INTERVAL_NS = 250_000_000L;
    /**
     * The player's hands are traced this much smaller and closer to the eye, which looks the same. As they are then
     * within the 0.3 blocks that the player keeps from walls, they neither vanish into those nor get dark there.
     */
    private static final float HAND_SCALE = 0.3f;
    /** Vanilla's, for the hands. */
    private static final float HAND_NEAR_PLANE = 0.05f;

    private static SunflowerRenderer instance;

    private final SunflowerVulkanContext ctx = new SunflowerVulkanContext();
    private final SectionBlasManager sections = new SectionBlasManager(this.ctx);
    private final FoliageClassifier foliageClassifier = new FoliageClassifier();
    private final WavingFoliage foliage = new WavingFoliage(this.ctx);
    private final TextureTable textures = new TextureTable(this.ctx);
    private final MaterialClassifier materials = new MaterialClassifier();
    private final DistantTerrain distantTerrain = new DistantTerrain(this.ctx, this.materials, this.foliageClassifier);
    private final DynamicScene dynamic = new DynamicScene(this.ctx, this.textures, this.materials);
    private final TlasBuilder tlas = new TlasBuilder(this.ctx);
    private final BlockEmitters blockEmitters = new BlockEmitters();
    private final EntityLights entityLights = new EntityLights(this.blockEmitters);
    private final SectionUpload upload = new SectionUpload(this.ctx);
    private final LightGrid lights = new LightGrid(this.ctx, this.blockEmitters, this.entityLights);
    private final NoiseTexture noise = new NoiseTexture(this.ctx, NoiseTexture.NOISE);
    private final NoiseTexture waves = new NoiseTexture(this.ctx, NoiseTexture.WAVES);
    private final FrameUniforms uniforms = new FrameUniforms(this.ctx, this.lights);
    private final FrameTargets targets = new FrameTargets(this.ctx);
    private final WeatherColumns weather = new WeatherColumns(this.ctx, this.textures);
    private final SceneEffects effects = new SceneEffects(this.ctx, this.textures, this.entityLights);
    private final RadianceCache radianceCache = new RadianceCache(this.ctx);
    private final FrameDenoisers denoiser = new FrameDenoisers(this.ctx);
    private final Ngx ngx = new Ngx(this.ctx);
    private final Upscaler upscaler = new Upscaler(this.ctx, this.ngx);
    private final SceneBindings sceneBindings = new SceneBindings(this.ctx, this.uniforms, this.tlas, this.textures,
            this.lights, this.noise, this.waves, this.effects, this.radianceCache);
    private final HdrOutput hdr = new HdrOutput(this.ctx);
    private final FrameWarp frameWarp = new FrameWarp(this.ctx);
    private final FrameGenerator frameGenerator = new FrameGenerator(this.ctx, this.ngx, this.hdr);
    private final FramePresenter framePresenter = new FramePresenter(this.ctx, this.frameGenerator, this.hdr);
    private final Matrix4f projection = new Matrix4f();

    private volatile boolean enabled = SunflowerConfig.HANDLER.instance().enabled;
    private final RenderPasses passes = new RenderPasses(this.ctx, this.sceneBindings);
    /** As it was traced. {@code null} if there is none that the next frame could compare to. */
    private @Nullable TracedPicture previousPicture;
    /** Only a fully traced margin can fill exposed edges on the next turn. */
    private boolean previousHasMargin;
    /** What the display got to see of {@link #previousPicture}. */
    private @Nullable CameraView previousShown;
    private int frame;
    private boolean tracesHands;
    /** Where the display shows the hands of the frame that is being drawn, {@code null} without any. */
    private @Nullable HandArea handArea;
    /** Whether a generated picture is shown before this frame. */
    private boolean generates;
    private boolean closed;
    private RendererStats cachedStats;
    private long lastStatsUpdateNs;
    private final FrameStatusTracker frameStatus = new FrameStatusTracker();
    private final ShaderPreparation shaderPreparation;

    private SunflowerRenderer(ShaderPreparation shaderPreparation) {
        this.shaderPreparation = shaderPreparation;
        shaderPreparation.track(this.ctx.pipelines);
    }

    /** @param shaderPreparation holds the loading screen until the pipelines that the renderer starts with exist */
    public static void start(ShaderPreparation shaderPreparation) {
        instance = new SunflowerRenderer(shaderPreparation);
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

    /** Vanilla draws its own weather outside traced frames, including in panoramas. */
    public boolean needsWeatherColumns() {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        return !this.isActive() || config.weatherEffects && config.debugView != DebugView.WIREFRAME;
    }

    /** Whether this frame's hands are ours to draw, see {@code HandLayerPass}, and not vanilla's. */
    public boolean tracesHands() {
        return this.tracesHands && this.isActive();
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

    public ShaderPreparation shaderPreparation() {
        return this.shaderPreparation;
    }

    /** Render thread only. */
    public HdrOutput hdr() {
        return this.hdr;
    }

    /** Render thread only. */
    public FrameWarp frameWarp() {
        return this.frameWarp;
    }

    /** Render thread only. */
    public Upscaler upscaler() {
        return this.upscaler;
    }

    /** Render thread only. */
    public FrameGenerator frameGenerator() {
        return this.frameGenerator;
    }

    /** Render thread only, except for {@code exclusively}. */
    public FramePresenter framePresenter() {
        return this.framePresenter;
    }

    /** How many times the images that frames are traced into have been made anew. For automated tests. */
    public int imageGeneration() {
        return this.targets.generation();
    }

    public DeviceReport deviceReport() {
        return new DeviceReport(this, this.ctx.apiVersion, this.denoiser.status(), this.ngx.sdkVersion());
    }

    /** What the last traced frame was made of, {@code null} if none was traced since the world or the mode changed. */
    public @Nullable FrameStatus currentFrame() {
        return this.frameStatus.status();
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
                this.sections.stats(this.upload),
                this.distantTerrain.stats(),
                this.foliage.stats(),
                this.dynamic.stats(),
                this.tlas.stats(),
                this.lights.stats(),
                this.targets.imageBytes() + this.upscaler.imageBytes() + this.passes.post.imageBytes()
                        + this.passes.hands.imageBytes()
                        + this.passes.warp.imageBytes() + this.passes.generationInputs.imageBytes()
                        + this.frameGenerator.imageBytes() + this.hdr.imageBytes(),
                this.targets.reservoirBytes(),
                this.radianceCache.sizeBytes(),
                this.denoiser.stats(),
                this.ctx.mappedBuffers.stats(),
                this.frameWarp.stats(),
                this.framePresenter.stats(),
                this.frameStatus.status(),
                this.ctx.profiler.timings(),
                this.radianceCache.occupancy());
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
        AbstractTexture atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true);
        this.textures.beginFrame((VulkanGpuTextureView) atlas.getTextureView(), (VulkanGpuSampler) sampler);

        this.dynamic.beginFrame(state.cameraRenderState.pos);
    }

    /**
     * Takes the outline of the targeted block out of vanilla's hands if the settings ask for another look.
     *
     * @return whether vanilla must not draw it
     */
    public boolean takeSelectionOutline(LevelRenderState state) {
        BlockOutlineRenderState outline = state.blockOutlineRenderState;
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

    public DistantTerrain distantTerrain() {
        return this.distantTerrain;
    }

    public void releaseScene() {
        this.distantTerrain.clear();
        this.tlas.clear();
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
        this.cachedStats = null;
        this.frameStatus.reset();
        this.dynamic.clear();
        this.uniforms.resetHistory();
        this.radianceCache.reset();
        this.resetPictureHistory();
    }

    private void resetPictureHistory() {
        this.denoiser.resetHistory();
        this.upscaler.resetHistory();
        this.frameGenerator.resetHistory();
        this.frameWarp.resetHistory();
        this.passes.hands.resetHistory();
        this.previousPicture = null;
        this.previousShown = null;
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
        if (!desired) {
            // Everything that is as large as the screen, and what only statistics need. The pipelines stay.
            this.radianceCache.countOccupancy(false);
            this.frameGenerator.release();
            this.passes.generationInputs.release();
            this.upscaler.release();
            this.passes.warp.release();
            this.passes.hands.release();
            this.passes.post.release();
            this.hdr.release();
            this.denoiser.releaseImages();
            this.targets.release();
        }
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

    /**
     * Starts picking up recompiled shaders from disk, in the background. The current pipelines stay if any of the new
     * ones fails.
     *
     * @param whenReloaded hears from {@link #pollShaderReload} whether it worked
     */
    public void reloadShaders(Consumer<Boolean> whenReloaded) {
        this.ctx.pipelines.reload(whenReloaded);
    }

    /** Between two frames, as one frame is drawn with the shaders of one reload. */
    public void pollShaderReload() {
        this.ctx.pipelines.poll();
    }

    /** Traces the frame outside any render pass once vanilla has cleared its main target. */
    public void render(RenderTarget target, LevelRenderState state) {
        if (!this.isActive()) {
            return;
        }

        // Views of a buffer skip post-processing, the warp and generated frames, so that they show exact values. The
        // view of the display's brightness shows the finished picture, and only does without generated frames.
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        DebugView debugView = config.debugView != null ? config.debugView : DebugView.NONE;
        boolean showsDebugView = debugView.bufferView() != DebugView.NONE;
        this.generates = debugView == DebugView.NONE && this.framePresenter.isActive();
        int pictureWidth = this.frameWarp.tracedPixels(target.width, showsDebugView);
        int pictureHeight = this.frameWarp.tracedPixels(target.height, showsDebugView);
        boolean upscales = this.upscaler.beginFrame(
                config.upscaler, showsDebugView ? null : config.upscaling, pictureWidth, pictureHeight);
        int tracedWidth = upscales ? this.upscaler.tracedWidth() : pictureWidth;
        int tracedHeight = upscales ? this.upscaler.tracedHeight() : pictureHeight;

        this.frame = (this.frame + 1) % SunflowerVulkanContext.FRAMES_IN_FLIGHT;
        boolean nativePicture = !upscales && !showsDebugView;
        boolean keepEdges = config.frameWarp && !showsDebugView;
        boolean imagesAreNew = this.targets.beginFrame(
                tracedWidth, tracedHeight, debugView.bufferView(), nativePicture && config.taa, keepEdges);
        boolean warps = this.frameWarp.begin(state.cameraRenderState, showsDebugView);
        PictureSettings picture = new PictureSettings(pictureWidth, pictureHeight,
                this.frameWarp.unusedMargin(target.width, pictureWidth, tracedWidth),
                this.frameWarp.unusedMargin(target.height, pictureHeight, tracedHeight), upscales);
        this.hdr.beginFrame(target.width, target.height, debugView, upscales,
                this.passes.selectionOutline.needsBackdrop());
        imagesAreNew |= this.passes.post.beginFrame(picture, nativePicture && config.fxaa, keepEdges);
        if (keepEdges) {
            this.passes.warp.resize(target.width, target.height);
        } else {
            this.passes.warp.release();
        }

        CameraView shown = CameraView.of(this.projection, state.cameraRenderState);
        CameraView ahead = this.frameWarp.ahead(shown, state.cameraRenderState);
        CameraView tracedView = pictureWidth == target.width && pictureHeight == target.height
                ? ahead
                : ahead.widened((float) pictureWidth / target.width, (float) pictureHeight / target.height);

        Minecraft minecraft = Minecraft.getInstance();
        float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        // Both go on while F3 is closed, so that it has its numbers the moment it opens.
        this.radianceCache.countOccupancy(config.debugMemory);
        this.lights.update(minecraft.player, partialTicks);
        // A debug view has no exposure to show them in, so vanilla draws its own on it.
        this.tracesHands = config.tracedHands && !showsDebugView;
        this.handArea = this.tracesHands ? this.captureHands(ahead, state.cameraRenderState, target) : null;
        if (this.handArea != null) {
            this.passes.hands.resize(target.width, target.height, this.lights.heldLight() != null);
        } else {
            this.passes.hands.skipFrame();
        }
        this.passes.post.prepareScratch(this.handArea != null || this.hdr.display.isHdr());
        // The margin of the traced picture doesn't count, as it changes the focal length by as much as the height. Nor
        // does an upscaler: textures stay as fine as the picture is, and it finds their detail over the frames.
        float pixelSpread = 2 / (this.projection.m11() * target.height);
        this.distantTerrain.beginFrame(minecraft.level, state.cameraRenderState.pos,
                minecraft.options.getEffectiveRenderDistance());
        FrameView view = this.uniforms.write(
                this.frame, tracedView, pixelSpread, state, this.targets, debugView.bufferView(),
                picture, this.distantTerrain.renderDistanceBlocks(), imagesAreNew, this.denoiser.isAvailable());
        if (!view.hasHistory()) {
            this.resetPictureHistory();
        }
        this.targets.prepareLighting(view);
        this.denoiser.beginFrame(view, tracedWidth, tracedHeight);
        boolean wireframe = debugView == DebugView.WIREFRAME;
        if (!wireframe) {
            this.effects.write(this.frame, state.cameraRenderState.pos);
            this.weather.write(this.frame, state);
        }

        TracedPicture traced = new TracedPicture(
                showsDebugView ? this.targets.image(Target.DEBUG) : this.passes.post.picture(),
                this.targets.image(Target.DEPTH), tracedView);
        if (!warps) {
            this.beginGeneratedFrame(target, shown, view.frameSeconds());
        }

        this.ctx.runTransient(cb -> {
            this.ctx.profiler.begin(cb, this.frame, config.debugPerformance);
            Vec3 camera = state.cameraRenderState.pos;
            this.upload.beginFrame(cb, this.frame);
            this.lights.record(this.upload, camera);
            this.sections.update(cb, camera, this.upload);
            this.distantTerrain.update(cb, this.sections, this.upload);
            this.upload.endFrame();
            this.ctx.profiler.mark(cb, Section.GEOMETRY, "terrain");
            this.foliage.update(cb, this.passes.wavingUpdate, this.sections, view.wind(), camera);
            this.ctx.profiler.mark(cb, Section.GEOMETRY, "foliage");
            this.dynamic.build(cb, this.frame);
            this.ctx.profiler.mark(cb, Section.GEOMETRY, "dynamic geometry");
            this.ctx.barriers.buildToBuild(cb);
            this.tlas.build(cb, this.frame, this.sections, this.foliage, this.distantTerrain, this.dynamic, camera);
            this.sceneBindings.write(this.frame, this.targets);
            if (!wireframe) {
                this.passes.skyPalette.descriptors.buffer(0, this.sceneBindings.skyPalette);
                this.passes.skyPalette.dispatch(cb, this.frame, 1, 1);
            }
            this.ctx.barriers.sceneToTracing(cb);
            this.ctx.profiler.mark(cb, Section.GEOMETRY, "acceleration structures");

            if (wireframe) {
                this.radianceCache.reset();
                this.passes.screen.get(Shader.WIREFRAME).record(cb, this.frame, this.targets);
                this.show(cb, target, traced, shown, ahead);
                return;
            }

            this.sceneBindings.descriptors.beginLighting(cb, this.frame);
            try {
                this.recordLight(cb, view);
            } finally {
                this.sceneBindings.descriptors.endLighting();
            }
            this.denoise(cb, view, debugView);
            this.passes.composite.record(cb, this.frame, this.targets,
                    debugView.showsNoisyLight() ? Map.of() : this.denoiser.outputs(), this.weather);
            SunflowerImage scene = this.targets.color(this.frame);
            if (upscales) {
                scene = this.upscaler.record(cb, this.frame, this.targets, view);
            } else if (view.antiAliases()) {
                this.ctx.barriers.computeToCompute(cb);
                this.passes.temporalAntiAliasing.record(cb, this.frame, this.targets);
                scene = this.targets.image(Target.ANTI_ALIASED);
            }

            if (!showsDebugView) {
                if (!upscales) {
                    this.ctx.barriers.computeToCompute(cb);
                }
                this.passes.post.record(cb, this.frame, this.targets, scene, target.width, target.height);
            }
            if (!warps) {
                // In the split frame runTransient already orders the two submissions. Here the hands reuse
                // post-processing scratch and exposure, and generation reads the traced motion.
                if (this.handArea != null || this.generates) {
                    this.ctx.barriers.computeToCompute(cb);
                }
                this.show(cb, target, traced, shown, ahead);
            }
        });

        CameraView latched = warps ? this.frameWarp.latch(shown, state.cameraRenderState) : shown;
        if (warps) {
            this.beginGeneratedFrame(target, latched, view.frameSeconds());
            this.ctx.runTransient(cb -> {
                // The GPU has nothing to do in between, unlike with a queue of frames.
                this.ctx.profiler.mark(cb, Section.GAPS, "idle for late latch");
                this.show(cb, target, traced, latched, ahead);
            });
            this.frameWarp.submitPicture();
        }
        this.previousPicture = showsDebugView ? null : traced;
        this.previousHasMargin = picture.unusedX() == 0 && picture.unusedY() == 0;
        this.previousShown = latched;

        this.frameStatus.record(new FrameStatus(tracedWidth, tracedHeight, target.width, target.height,
                upscales ? config.upscaler : null, config.upscaling, this.frameGenerator.lastGenerated(), debugView, 0));
    }

    /**
     * Tells the frame generator what this frame shows, or frees what it holds. Outside of the frame's command buffers,
     * as new images need commands of their own.
     *
     * @param view what {@link #show} gets
     */
    private void beginGeneratedFrame(RenderTarget target, CameraView view, float frameSeconds) {
        GenerationInputsPass inputs = this.passes.generationInputs;
        if (!this.generates) {
            this.frameGenerator.release();
            inputs.release();
            return;
        }

        // Its motion vectors lead nowhere without the views of the frame before.
        if (this.previousPicture == null || this.previousShown == null) {
            this.frameGenerator.resetHistory();
        }
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (config.frameWarp || this.targets.width() != target.width || this.targets.height() != target.height) {
            inputs.resize(target.width, target.height);
            this.frameGenerator.beginFrame(config.frameGenerator, inputs.depth(), inputs.motion(), view, frameSeconds);
        } else {
            inputs.release();
            this.frameGenerator.beginFrame(config.frameGenerator, this.targets.image(Target.DEPTH),
                    this.targets.image(Target.PICTURE_MOTION), view, frameSeconds);
        }
    }

    /**
     * Once vanilla's main target shows all of the world and none of what stays in place on screen: hands, effects
     * like fire before the eyes, the crosshair of F3, and the HUD. Generated frames only move what is there now, and
     * the hands go on top of it.
     */
    public void endWorld(RenderTarget target) {
        boolean generates = this.frameGenerator.isGenerating();
        if (!generates && !this.passes.hands.hasHands()) {
            return;
        }

        // The generator's picture of the world is encoded for the display with HDR, and no backdrop for the hands.
        this.passes.hands.prepareBackdrop(generates && !this.hdr.display.isHdr());
        this.ctx.runTransient(cb -> {
            // Vanilla has just drawn its overlays there.
            this.ctx.barriers.full(cb);
            long colorImage = ((VulkanGpuTexture) target.getColorTexture()).vkImage();
            long colorView = ((VulkanGpuTextureView) target.getColorTextureView()).vkImageView();
            this.ctx.profiler.mark(cb, Section.GAPS, "world overlays");
            long backdrop = VK12.VK_NULL_HANDLE;
            if (generates) {
                backdrop = this.frameGenerator.keepWorldPicture(cb, colorImage, colorView);
                this.ctx.profiler.count("generation snapshot pixels", (long) target.width * target.height);
                this.ctx.profiler.mark(cb, Section.GENERATION, "generation snapshot");
            }
            this.passes.hands.draw(cb, backdrop, colorImage, colorView);
            this.ctx.profiler.mark(cb, Section.POST, "hand overlay");
        });
    }

    /**
     * Adds the player's hands to the dynamic scene, where {@code view} shows them as vanilla's own projection would.
     *
     * @return where that is on the display, {@code null} if vanilla shows none
     */
    private @Nullable HandArea captureHands(CameraView view, CameraRenderState camera, RenderTarget target) {
        HandSubmitter submitter = (HandSubmitter) Minecraft.getInstance().gameRenderer;
        Projection projection = submitter.sunflower$handProjection();
        if (projection == null) {
            return null;
        }

        // render3dHud sets up the same projection later. Minecraft keeps the matrix until its parameters change.
        projection.setupPerspective(HAND_NEAR_PLANE, camera.depthFar, camera.hudFov, target.width, target.height);

        // Submit once in vanilla's hand space. Only the vertices for tracing move to the predicted view.
        Matrix4f placement = view.fromOverlay(projection.getMatrix(new Matrix4f()));
        Matrix4f rotation = view.viewToWorld();
        Matrix4f position = new Matrix4f(rotation).scale(HAND_SCALE).mul(camera.viewRotationMatrix);
        HandPlacement hand = new HandPlacement(position, rotation.mul(camera.viewRotationMatrix), placement,
                view.worldToClip());
        this.dynamic.beginHand(hand);
        submitter.sunflower$submitHands(this.dynamic);
        this.dynamic.endObject();
        return hand.area(target.width, target.height);
    }

    /**
     * With no lead or late turn, widening only added an integer margin. Display mapping crops it.
     * Keep the full traced picture for the next turn and for frame generation.
     */
    private void show(VkCommandBuffer cb, RenderTarget target, TracedPicture traced, CameraView view, CameraView ahead) {
        TracedPicture picture = traced;
        if (this.handArea != null) {
            boolean translucent = this.dynamic.blases().stream()
                    .anyMatch(blas -> blas.mask() == TlasBuilder.MASK_HAND_TRANSLUCENT);
            this.passes.hands.record(cb, this.frame, translucent,
                    this.passes.post.exposure(), this.passes.post.scratch());
        }
        if (view != ahead) {
            boolean tintsEdges = SunflowerConfig.HANDLER.instance().frameWarpDebug;
            picture = this.passes.warp.record(cb, this.frame, traced,
                    this.previousHasMargin ? this.previousPicture : null, view, tintsEdges);
        }
        if (this.passes.generationInputs.isNeeded()) {
            this.passes.generationInputs.record(
                    cb, this.frame, traced, this.targets.image(Target.PICTURE_MOTION), view,
                    this.previousPicture == null ? null : this.previousPicture.view(), this.previousShown);
        }

        long targetColor = ((VulkanGpuTextureView) target.getColorTextureView()).vkImageView();
        long targetDepth = ((VulkanGpuTextureView) target.getDepthTextureView()).vkImageView();
        SunflowerImage backdrop = this.hdr.backdrop(cb, picture.color(), this.passes.post.scratch(),
                ((VulkanGpuTexture) target.getColorTexture()).vkImage());
        this.ctx.barriers.computeToOutput(cb);
        this.hdr.show(cb, picture, backdrop, targetColor, targetDepth, target.width, target.height);
        this.passes.selectionOutline.write(cb, this.frame, backdrop, targetColor, targetDepth,
                target.width, target.height, view.worldToClip(), view.camera());
    }

    /** Finds the surfaces on screen and all light on them and in the air before them. */
    private void recordLight(VkCommandBuffer cb, FrameView view) {
        Map<ScreenPass.Shader, ScreenPass> screen = this.passes.screen;
        if (view.timeJumped()) {
            this.radianceCache.reset();
        }
        // The G-buffer doesn't need the cache, so the GPU may overlap them.
        this.radianceCache.update(cb, this.frame, this.passes.radianceCacheResolve);
        screen.get(view.rainPuddles() ? Shader.GBUFFER : Shader.GBUFFER_DRY).record(cb, this.frame, this.targets);
        this.ctx.barriers.computeToCompute(cb);

        // These don't depend on each other, so the GPU may overlap them.
        if (this.handArea != null) {
            this.passes.hands.recordLight(cb, this.frame, this.handArea);
        }
        screen.get(Shader.SUN_SHADOW).record(cb, this.frame, this.targets);
        // Read the G-buffer's water hit before translucency replaces it with the light of the layers.
        if (view.translucentLight()) {
            screen.get(Shader.TRANSLUCENT_LIGHT).record(cb, this.frame, this.targets, view.cachePathSpacing());
        }
        if (view.airGrid()) {
            screen.get(Shader.AIR_REACH).record(cb, this.frame, this.targets);
        }
        if (view.emissiveLights()) {
            screen.get(Shader.RESTIR_DI_TEMPORAL).record(cb, this.frame, this.targets);
        }
        if (view.emissiveLights() || view.airGrid() || this.handArea != null) {
            this.ctx.barriers.computeToCompute(cb);
        }
        if (this.handArea != null) {
            this.passes.hands.resolveLight(cb, this.frame);
        }
        if (view.airGrid()) {
            screen.get(Shader.AIR_VISIBILITY).record(cb, this.frame, this.targets);
        }
        if (view.emissiveLights()) {
            screen.get(Shader.RESTIR_DI_SPATIAL).record(cb, this.frame, this.targets);
        }
        this.ctx.barriers.computeToCompute(cb);

        // Nor do these.
        screen.get(Shader.TRANSLUCENCY).record(cb, this.frame, this.targets);
        if (view.diffuseLight()) {
            screen.get(Shader.GI_DIFFUSE).record(cb, this.frame, this.targets);
        }
        screen.get(Shader.RADIANCE_CACHE_UPDATE).record(cb, this.frame, this.targets, view.cachePathSpacing());
        if (view.specularLight()) {
            screen.get(Shader.GI_SPECULAR).record(cb, this.frame, this.targets);
        }
        if (view.airGrid()) {
            screen.get(Shader.AIR_LIGHT).record(cb, this.frame, this.targets);
        }
        if (view.clouds()) {
            screen.get(Shader.CAMERA_CLOUDS).record(cb, this.frame, this.targets);
        }
        this.ctx.barriers.computeToCompute(cb);

        if (view.lightChanges()) {
            screen.get(Shader.LIGHT_CHANGE).record(cb, this.frame, this.targets);
            this.ctx.barriers.computeToCompute(cb);
            screen.get(Shader.LIGHT_CONFIDENCE).record(cb, this.frame, this.targets);
        }
        if (view.volumetrics()) {
            screen.get(Shader.VOLUMETRIC).record(cb, this.frame, this.targets);
        }
        if (view.lightChanges()) {
            this.ctx.barriers.computeToCompute(cb);
        }
    }

    private void denoise(VkCommandBuffer cb, FrameView view, DebugView debugView) {
        // A noisy view reads the inputs directly. Do not reproject across the skipped frames.
        if (debugView.showsNoisyLight()) {
            this.denoiser.resetHistory();
        } else if (this.denoiser.record(cb, this.frame, view, this.targets)) {
            this.ctx.barriers.computeToCompute(cb);
            return;
        }
        if (view.volumetrics() && !view.lightChanges()) {
            this.ctx.barriers.computeToCompute(cb);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.distantTerrain.close();
        this.sections.close();
        this.foliage.close();
        this.dynamic.close();
        this.tlas.close();
        this.hdr.close();
        this.passes.close();
        this.sceneBindings.close();
        this.lights.close();
        this.upload.close();
        this.effects.close();
        this.radianceCache.close();
        this.denoiser.close();
        this.upscaler.close();
        this.framePresenter.close();
        this.frameGenerator.close();
        // After both, whose features NGX has to release before it shuts down.
        this.ngx.close();
        this.targets.close();
        this.weather.close();
        this.frameWarp.close();
        this.uniforms.close();
        this.textures.close();
        this.noise.close();
        this.waves.close();
        this.ctx.profiler.close();
        this.ctx.pipelineCache.close();
    }
}
