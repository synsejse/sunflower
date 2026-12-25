package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.loading.ShaderPreparation;
import com.synsenetwork.sunflower.client.render.ScreenPass.Shader;
import com.synsenetwork.sunflower.client.render.environment.Caustics;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.environment.NoiseTexture;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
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
import com.synsenetwork.sunflower.client.render.photo.PhotoMode;
import com.synsenetwork.sunflower.client.render.photo.PhotoSample;
import com.synsenetwork.sunflower.client.render.post.PictureLook;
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
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.network.chat.Component;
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

    /**
     * A frame as the next one has to know it.
     *
     * @param traced    the picture as it was traced
     * @param hasMargin whether all around it was traced too, which only then can fill what a turn exposes at the edges
     * @param shown     what the display got to see of it
     */
    private record ShownPicture(TracedPicture traced, boolean hasMargin, CameraView shown) {
    }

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
    private final Wakes wakes = new Wakes(this.ctx);
    private final FrameUniforms uniforms = new FrameUniforms(this.ctx, this.lights, this.wakes);
    private final Caustics caustics = new Caustics(this.ctx, this.uniforms, this.waves);
    private final FrameTargets targets = new FrameTargets(this.ctx);
    private final WeatherColumns weather = new WeatherColumns(this.ctx, this.textures);
    private final ModSky modSky = new ModSky();
    private final SceneEffects effects = new SceneEffects(this.ctx, this.textures, this.entityLights);
    private final FrameDenoisers denoiser = new FrameDenoisers(this.ctx);
    private final Ngx ngx = new Ngx(this.ctx);
    private final Upscaler upscaler = new Upscaler(this.ctx, this.ngx);
    private final SceneBindings sceneBindings = new SceneBindings(this.ctx, this.uniforms, this.tlas, this.textures,
            this.lights, this.noise, this.waves, this.caustics, this.wakes, this.effects);
    private final HdrOutput hdr = new HdrOutput(this.ctx);
    private final FrameWarp frameWarp = new FrameWarp(this.ctx);
    private final FrameGenerator frameGenerator = new FrameGenerator(this.ctx, this.ngx, this.hdr);
    private final FramePresenter framePresenter = new FramePresenter(this.ctx, this.frameGenerator, this.hdr);
    private final Matrix4f projection = new Matrix4f();

    private volatile boolean enabled = SunflowerConfig.HANDLER.instance().enabled;
    private final RenderPasses passes = new RenderPasses(this.ctx, this.sceneBindings);
    private final PhotoMode photoMode = new PhotoMode(
            this.ctx, this.sceneBindings, this.uniforms.atmosphere());
    /** {@code null} if there is none that the next frame could be compared to. */
    private @Nullable ShownPicture previous;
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

    public SunflowerVulkanContext context() {
        return this.ctx;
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
    public FrameDenoisers denoisers() {
        return this.denoiser;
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

    /** Render thread only. */
    public PhotoMode photoMode() {
        return this.photoMode;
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
                        + this.passes.weather.imageBytes() + this.passes.hands.imageBytes()
                        + this.passes.warp.imageBytes() + this.passes.generationInputs.imageBytes()
                        + this.frameGenerator.imageBytes() + this.hdr.imageBytes()
                        + this.photoMode.exposure().imageBytes(),
                this.targets.reservoirBytes(),
                this.denoiser.stats(),
                this.ctx.mappedBuffers.stats(),
                this.frameWarp.stats(),
                this.framePresenter.stats(),
                this.frameStatus.status(),
                this.ctx.profiler.timings());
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
        this.textures.beginFrame((VulkanGpuTextureView) atlas.getTextureView(),
                SunflowerConfig.HANDLER.instance().anisotropicFilter);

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
        if (outline == null || outline.highContrast() || style == SelectionOutlineStyle.DEFAULT) {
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
        this.wakes.reset();
        this.resetFrameHistory();
    }

    private void resetFrameHistory() {
        this.denoiser.resetHistory();
        this.frameWarp.resetHistory();
        this.passes.hands.resetHistory();
        this.resetPictureHistory();
    }

    /** Only the finished picture. The light on its surfaces and the way that the camera turns still hold. */
    private void resetPictureHistory() {
        this.upscaler.resetHistory();
        this.frameGenerator.resetHistory();
        this.previous = null;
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
            // Everything that is as large as the screen. The pipelines stay.
            this.frameGenerator.release();
            this.passes.generationInputs.release();
            this.upscaler.release();
            this.passes.warp.release();
            this.passes.hands.release();
            this.passes.weather.release();
            this.passes.post.release();
            this.hdr.release();
            this.denoiser.releaseImages();
            this.modSky.release();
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

    public ModSky modSky() {
        return this.modSky;
    }

    /** Traces the frame outside any render pass once vanilla has cleared its main target. */
    public void render(RenderTarget target, LevelRenderState state, ModSky.Source modSkySource) {
        if (!this.isActive()) {
            return;
        }

        this.frame = (this.frame + 1) % SunflowerVulkanContext.FRAMES_IN_FLIGHT;
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        DebugView debugView = config.debugView;
        this.frameGenerator.request(
                config.frameGeneration ? config.frameGenerator : null, target.width, target.height);
        // The view of the display's brightness shows the finished picture, and only does without generated frames.
        // Those would delay the photo mode, where most frames show the same.
        this.generates = debugView == DebugView.NONE && !this.photoMode.isOpen() && this.framePresenter.isActive();
        CameraRenderState camera = state.cameraRenderState;
        PictureSettings settings = this.beginPicture(target, debugView.bufferView());
        this.frameWarp.beginFrame(camera, !settings.isFinished());
        int unusedX = this.frameWarp.unusedMargin(target.width, settings.width(), settings.tracedWidth());
        int unusedY = this.frameWarp.unusedMargin(target.height, settings.height(), settings.tracedHeight());

        CameraView shown = CameraView.of(this.projection, camera);
        CameraView ahead = this.frameWarp.ahead(shown, camera);
        CameraView widened = ahead.widened(
                (float) settings.width() / target.width, (float) settings.height() / target.height);
        this.updateScene(target, state, ahead, settings);
        PhotoSample photo = this.photoMode.beginFrame(widened, settings, this.sceneRevision());
        CameraView tracedFrom = this.photoMode.throughLens(widened, photo);
        PictureLook look = this.photoMode.look(config);
        // The margin of the traced picture doesn't count, as it changes the focal length by as much as the height.
        float pixelSpread = 2F * settings.height()
                / (this.projection.m11() * target.height * settings.tracedHeight());
        FrameView view = this.uniforms.write(this.frame, tracedFrom, pixelSpread, state, settings, look.exposure(),
                photo, unusedX, unusedY, this.distantTerrain.renderDistanceBlocks(), this.denoiser.isAvailable());
        if (!view.hasHistory()) {
            this.resetFrameHistory();
        } else if (view.newMedium()) {
            this.resetPictureHistory();
        }
        this.prepareImages(target, view, debugView);
        this.modSky.draw(modSkySource, state, view);

        SunflowerImage color = settings.isFinished() ? this.passes.post.picture() : this.targets.image(Target.DEBUG);
        TracedPicture traced = new TracedPicture(color, this.targets.image(Target.DEPTH), tracedFrom);
        int pictureScale = view.pictureScale();
        boolean latches = this.frameWarp.isActive();
        if (!latches) {
            this.beginGeneratedFrame(target, shown, view.frameMs());
        }
        this.ctx.runTransient(cb -> {
            this.ctx.profiler.begin(cb, this.frame, config.debugPerformance);
            this.recordScene(cb, view, camera.pos);
            if (debugView == DebugView.WIREFRAME) {
                this.passes.screen.get(Shader.WIREFRAME).record(cb, this.frame, this.targets);
            } else {
                this.recordLight(cb, view);
                this.denoise(cb, view, debugView);
                Map<Target, SunflowerImage> smooth =
                        debugView.showsNoisyLight() ? Map.of() : this.denoiser.outputs(view);
                this.recordTranslucency(cb, view, smooth);
                this.recordPicture(cb, view, debugView, target, smooth);
            }
            if (!latches) {
                this.show(cb, target, traced, look, pictureScale, shown, ahead);
            }
        });

        CameraView latched = latches ? this.frameWarp.latch(shown, camera) : shown;
        if (latches) {
            this.beginGeneratedFrame(target, latched, view.frameMs());
            this.ctx.runTransient(cb -> {
                // The GPU has nothing to do in between, unlike with a queue of frames.
                this.ctx.profiler.mark(cb, Section.GAPS, "idle for late latch");
                this.show(cb, target, traced, look, pictureScale, latched, ahead);
            });
            this.frameWarp.submitPicture();
        }

        Consumer<Component> photoRequest = this.photoMode.takePhotoRequest();
        if (photoRequest != null) {
            this.savePhoto(target, traced, pictureScale, photoRequest);
        }
        boolean isComparable = settings.isFinished() && pictureScale == 1;
        this.previous = isComparable ? new ShownPicture(traced, unusedX == 0 && unusedY == 0, latched) : null;
        this.frameStatus.record(new FrameStatus(settings.tracedWidth(), settings.tracedHeight(),
                target.width, target.height, settings.upscaled() ? config.upscaler : null, config.upscaling,
                this.frameGenerator.lastGenerated(), debugView, 0));
    }

    /**
     * Readies the upscaler, which decides how large the frame is traced. Views of a buffer skip post-processing, the
     * warp and generated frames, so that they show exact values.
     *
     * @param bufferView {@link DebugView#bufferView}
     */
    private PictureSettings beginPicture(RenderTarget target, DebugView bufferView) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        boolean showsBuffer = bufferView != DebugView.NONE;
        int width = this.frameWarp.tracedPixels(target.width, showsBuffer);
        int height = this.frameWarp.tracedPixels(target.height, showsBuffer);
        this.upscaler.beginFrame(config.upscaler, showsBuffer ? null : config.upscaling, width, height);

        boolean upscales = this.upscaler.isActive();
        return new PictureSettings(
                upscales ? this.upscaler.tracedWidth() : width, upscales ? this.upscaler.tracedHeight() : height,
                width, height, upscales, this.upscaler.denoises(), config.frameWarp && !showsBuffer, bufferView);
    }

    /** Follows what the CPU alone knows of the world. Has to come before {@link #uniforms} are written. */
    private void updateScene(RenderTarget target, LevelRenderState state, CameraView ahead, PictureSettings settings) {
        Minecraft minecraft = Minecraft.getInstance();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        CameraRenderState camera = state.cameraRenderState;
        this.lights.update(minecraft.player, minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false),
                this.photoMode.hiddenPlayer() == null, this.photoMode.playerTurnDegrees());
        this.distantTerrain.beginFrame(
                minecraft.level, camera.pos, minecraft.options.getEffectiveRenderDistance());
        this.effects.write(this.frame, camera.pos, this.photoMode.timeMs());
        this.weather.write(this.frame, state);
        this.wakes.beginFrame(this.frame, state);
        this.foliage.beginFrame(state);

        // A debug view has no exposure to show them in, so vanilla draws its own on it.
        this.tracesHands = config.tracedHands && settings.isFinished();
        this.handArea = this.tracesHands ? this.captureHands(ahead, camera, target) : null;
    }

    /** Grows with everything that is still loaded and built while the world itself stands still. */
    private long sceneRevision() {
        return this.sections.revision() + this.distantTerrain.revision() + this.foliage.revision()
                + this.textures.revision() + this.lights.revision();
    }

    /** Outside of the frame's command buffers, as new images need commands of their own. */
    private void prepareImages(RenderTarget target, FrameView view, DebugView debugView) {
        PictureSettings settings = view.picture();
        this.targets.beginFrame(view);
        this.denoiser.beginFrame(view);
        if (this.photoMode.isOpen()) {
            this.photoMode.exposure().resize(
                    settings.width(), settings.height(), this.photoMode.settings().photoScale);
        }
        this.passes.weather.beginFrame(view, this.weather);
        this.passes.post.beginFrame(
                settings, view.pictureScale(), this.handArea != null || this.hdr.display.isHdr());
        this.hdr.beginFrame(target.width, target.height, debugView, settings.upscaled(),
                this.passes.selectionOutline.needsBackdrop());

        if (this.handArea != null) {
            this.passes.hands.resize(target.width, target.height, this.lights.heldLight() != null);
        } else {
            this.passes.hands.skipFrame();
        }
        if (settings.warps()) {
            this.passes.warp.resize(target.width, target.height);
        } else {
            this.passes.warp.release();
        }
    }

    /**
     * Tells the frame generator what this frame shows, or frees what it holds. Outside of the frame's command buffers,
     * as new images need commands of their own.
     *
     * @param view what {@link #show} gets
     */
    private void beginGeneratedFrame(RenderTarget target, CameraView view, float frameMs) {
        GenerationInputsPass inputs = this.passes.generationInputs;
        if (!this.generates) {
            this.frameGenerator.release();
            inputs.release();
            return;
        }

        // Its motion vectors lead nowhere without the views of the frame before.
        if (this.previous == null) {
            this.frameGenerator.resetHistory();
        }
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (config.frameWarp || this.targets.width() != target.width || this.targets.height() != target.height) {
            inputs.resize(target.width, target.height);
            this.frameGenerator.beginFrame(inputs.depth(), inputs.motion(), view, frameMs);
        } else {
            inputs.release();
            this.frameGenerator.beginFrame(this.targets.image(Target.DEPTH),
                    this.targets.image(Target.PICTURE_MOTION), view, frameMs);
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
     * Draws the finished picture into vanilla's main target. With no lead or late turn, it only has a margin more than
     * the display shows, which display mapping crops. The next turn and frame generation get all of it.
     *
     * @param look  how the picture was exposed, and how to grade it
     * @param scale {@link FrameView#pictureScale}
     * @param view  what the display gets to see
     * @param ahead what it would without a turn since the frame was traced
     */
    private void show(VkCommandBuffer cb, RenderTarget target, TracedPicture traced, PictureLook look,
                      int scale, CameraView view, CameraView ahead) {
        // The hands reuse post-processing scratch and exposure, and the warp and generation read the picture.
        this.ctx.barriers.computeToCompute(cb);
        if (this.handArea != null) {
            this.passes.hands.record(cb, this.frame, this.passes.post.exposure(), this.passes.post.scratch());
        }

        ShownPicture previous = this.previous;
        TracedPicture picture = traced;
        if (view != ahead) {
            TracedPicture edges = previous != null && previous.hasMargin() ? previous.traced() : null;
            picture = this.passes.warp.record(
                    cb, this.frame, traced, edges, view, SunflowerConfig.HANDLER.instance().frameWarpDebug);
        }
        if (this.passes.generationInputs.isNeeded()) {
            this.passes.generationInputs.record(
                    cb, this.frame, traced, this.targets.image(Target.PICTURE_MOTION), view,
                    previous != null ? previous.traced().view() : null, previous != null ? previous.shown() : null);
        }

        long targetColor = ((VulkanGpuTextureView) target.getColorTextureView()).vkImageView();
        long targetDepth = ((VulkanGpuTextureView) target.getDepthTextureView()).vkImageView();
        SunflowerImage backdrop = this.hdr.backdrop(cb, picture.color(), look, scale,
                this.passes.post.scratch(), ((VulkanGpuTexture) target.getColorTexture()).vkImage());
        this.ctx.barriers.computeToOutput(cb);
        this.hdr.show(cb, picture, backdrop, targetColor, targetDepth, target.width, target.height);
        this.passes.selectionOutline.write(cb, this.frame, backdrop, targetColor, targetDepth,
                target.width, target.height, view.worldToClip(), view.camera());
    }

    /**
     * Draws the picture that {@link #show} has shown once more, without a screen or HUD on it, for vanilla to save it
     * as a screenshot in the background.
     *
     * @param scale {@link FrameView#pictureScale}
     */
    private void savePhoto(RenderTarget target, TracedPicture traced, int scale, Consumer<Component> whenSaved) {
        TextureTarget photo = new TextureTarget("Sunflower photo", target.width * scale, target.height * scale,
                GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        long color = ((VulkanGpuTextureView) photo.getColorTextureView()).vkImageView();
        long depth = ((VulkanGpuTextureView) photo.getDepthTextureView()).vkImageView();
        this.ctx.runTransient(cb -> this.hdr.showForFile(cb, traced, color, depth, photo.width, photo.height));

        Screenshot.grab(Minecraft.getInstance().gameDirectory, null, photo, 1, whenSaved);
        photo.destroyBuffers();
    }

    /** Uploads what has changed in the world and builds the acceleration structures over it. */
    private void recordScene(VkCommandBuffer cb, FrameView view, Vec3 camera) {
        this.upload.beginFrame(cb, this.frame);
        this.lights.record(this.upload, camera);
        this.sections.update(cb, camera, this.upload);
        this.distantTerrain.update(cb, this.sections, this.upload);
        this.upload.endFrame();
        this.ctx.profiler.mark(cb, Section.GEOMETRY, "terrain");
        this.foliage.update(cb, this.frame, this.passes.wavingUpdate, this.sections, view.wind(), camera);
        this.ctx.profiler.mark(cb, Section.GEOMETRY, "foliage");
        this.dynamic.build(cb, this.frame);
        this.ctx.profiler.mark(cb, Section.GEOMETRY, "dynamic geometry");

        this.ctx.barriers.buildToBuild(cb);
        this.tlas.build(cb, this.frame, this.sections, this.foliage, this.distantTerrain, this.dynamic, camera);
        this.sceneBindings.write(this.frame, this.targets);
        this.passes.skyPalette.descriptors.buffer(0, this.sceneBindings.skyPalette);
        this.passes.skyPalette.dispatch(cb, this.frame, 1, 1);
        if (view.waterCaustics()) {
            this.caustics.record(cb, this.frame);
        }
        this.wakes.record(cb, this.frame, this.passes.wakeStep, this.passes.wakeSlope);
        this.ctx.barriers.sceneToTracing(cb);
        this.ctx.profiler.mark(cb, Section.GEOMETRY, "acceleration structures");
    }

    /** Finds the surfaces on screen and all light on them and in the air before them. */
    private void recordLight(VkCommandBuffer cb, FrameView view) {
        Map<ScreenPass.Shader, ScreenPass> screen = this.passes.screen;
        screen.get(view.rainPuddles() ? Shader.GBUFFER : Shader.GBUFFER_DRY).record(cb, this.frame, this.targets);
        this.ctx.barriers.computeToCompute(cb);

        // These don't depend on each other, so the GPU may overlap them.
        if (view.denoisesDiffuse() || view.denoisesSpecular()) {
            screen.get(Shader.HISTORY_TOLERANCE).record(cb, this.frame, this.targets);
        }
        screen.get(Shader.SUN_SHADOW).record(cb, this.frame, this.targets);
        // Read the G-buffer's water hit before translucency replaces it with the light of the layers.
        if (view.layerLight()) {
            screen.get(Shader.LAYER_LIGHT).record(cb, this.frame, this.targets);
        }
        if (view.airGrid()) {
            screen.get(Shader.AIR_REACH).record(cb, this.frame, this.targets);
        }
        if (view.emissiveLights()) {
            screen.get(Shader.RESTIR_DI_TEMPORAL).record(cb, this.frame, this.targets);
        }
        if (view.emissiveLights()) {
            this.ctx.barriers.computeToCompute(cb);
            screen.get(Shader.RESTIR_DI_SPATIAL).record(cb, this.frame, this.targets);
        }
        this.ctx.barriers.computeToCompute(cb);

        // Nor do these.
        if (view.airGrid()) {
            screen.get(Shader.AIR_LIGHT).record(cb, this.frame, this.targets);
        }
        if (view.mirrorLight()) {
            screen.get(Shader.MIRROR_LIGHT).record(cb, this.frame, this.targets);
        }
        if (view.clouds()) {
            screen.get(Shader.CAMERA_CLOUDS).record(cb, this.frame, this.targets);
        }
        if (this.handArea != null) {
            this.passes.hands.recordLight(cb, this.frame, this.handArea);
        }
        if (view.restirPt()) {
            screen.get(Shader.RESTIR_PT_INITIAL).record(cb, this.frame, this.targets);
        } else if (view.diffuseLight()) {
            for (int ray = 0; ray < view.indirectRays(); ray++) {
                if (ray > 0) {
                    this.ctx.barriers.computeToCompute(cb);
                }
                screen.get(Shader.GI_DIFFUSE).recordRay(cb, this.frame, this.targets, ray);
            }
        }
        if (view.specularLight()) {
            screen.get(Shader.GI_SPECULAR).record(cb, this.frame, this.targets);
        }
        this.ctx.barriers.computeToCompute(cb);

        if (view.restirPt()) {
            screen.get(Shader.RESTIR_PT_TEMPORAL).record(cb, this.frame, this.targets);
            this.ctx.barriers.computeToCompute(cb);
            screen.get(Shader.RESTIR_PT_SPATIAL).record(cb, this.frame, this.targets);
            this.ctx.barriers.computeToCompute(cb);
        }
        if (view.lightChanges()) {
            screen.get(Shader.LIGHT_CHANGE).record(cb, this.frame, this.targets);
            this.ctx.barriers.computeToCompute(cb);
            screen.get(Shader.LIGHT_CONFIDENCE).record(cb, this.frame, this.targets);
        }
        this.ctx.barriers.computeToCompute(cb);
    }

    private void denoise(VkCommandBuffer cb, FrameView view, DebugView debugView) {
        // A noisy view reads the inputs directly. Do not reproject across the skipped frames.
        if (debugView.showsNoisyLight()) {
            this.denoiser.resetHistory();
            return;
        }
        this.denoiser.record(cb, this.frame, view, this.targets);
        this.ctx.barriers.computeToCompute(cb);
    }

    /**
     * Finds what is in front of the surfaces. Comes after the denoisers, as water and glass reflect the {@code smooth}
     * light of what is in the picture.
     */
    private void recordTranslucency(VkCommandBuffer cb, FrameView view, Map<Target, SunflowerImage> smooth) {
        this.passes.screen.get(Shader.TRANSLUCENCY).record(cb, this.frame, this.targets, smooth);
        this.ctx.barriers.computeToCompute(cb);

        if (view.volumetrics()) {
            this.passes.screen.get(Shader.VOLUMETRIC).record(cb, this.frame, this.targets);
            this.ctx.barriers.computeToCompute(cb);
        }
    }

    /** Makes the picture from the surfaces and their {@code smooth} light, or the debug view. */
    private void recordPicture(VkCommandBuffer cb, FrameView view, DebugView debugView, RenderTarget target,
                               Map<Target, SunflowerImage> smooth) {
        this.passes.composite.record(cb, this.frame, this.targets, smooth, this.modSky.view());
        if (view.needsGuides()) {
            // Its debug view goes over that of the composite.
            this.ctx.barriers.computeToCompute(cb);
            this.passes.screen.get(Shader.RECONSTRUCTION_GUIDES).record(cb, this.frame, this.targets);
        }
        if (!view.picture().isFinished()) {
            return;
        }

        SunflowerImage scene = this.targets.sceneLight();
        if (view.picture().upscaled() && view.photo() == null) {
            // Orders itself.
            scene = this.upscaler.record(cb, this.targets, view);
        } else {
            this.ctx.barriers.computeToCompute(cb);
        }
        if (view.antiAliases()) {
            this.passes.temporalAntiAliasing.record(cb, this.frame, this.targets);
            this.ctx.barriers.computeToCompute(cb);
            scene = this.targets.image(Target.ANTI_ALIASED);
        }
        if (this.passes.weather.isNeeded()) {
            this.passes.weather.record(cb, this.frame, view, this.targets, scene, this.weather);
            this.ctx.barriers.computeToCompute(cb);
            scene = this.passes.weather.picture();
        }
        if (this.photoMode.isOpen()) {
            this.photoMode.exposure().record(cb, this.frame, scene, view.photo());
            this.ctx.barriers.computeToCompute(cb);
            scene = this.photoMode.exposure().picture(view.pictureScale());
        }
        this.passes.post.record(cb, this.frame, this.targets, scene,
                target.width * view.pictureScale(), target.height * view.pictureScale());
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
        this.photoMode.close();
        this.passes.close();
        this.sceneBindings.close();
        this.lights.close();
        this.upload.close();
        this.effects.close();
        this.denoiser.close();
        this.upscaler.close();
        this.framePresenter.close();
        this.frameGenerator.close();
        // After both, whose features NGX has to release before it shuts down.
        this.ngx.close();
        this.targets.close();
        this.weather.close();
        this.modSky.close();
        this.frameWarp.close();
        this.caustics.close();
        this.wakes.close();
        this.uniforms.close();
        this.textures.close();
        this.noise.close();
        this.waves.close();
        this.ctx.close();
    }
}
