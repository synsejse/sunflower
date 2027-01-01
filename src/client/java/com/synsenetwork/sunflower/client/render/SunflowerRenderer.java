package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.loading.ShaderPreparation;
import com.synsenetwork.sunflower.client.render.environment.Environment;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.EffectUniforms;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameUniforms;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.render.hand.HandCapture;
import com.synsenetwork.sunflower.client.render.photo.PhotoFiles;
import com.synsenetwork.sunflower.client.render.photo.PhotoMode;
import com.synsenetwork.sunflower.client.render.photo.PhotoSample;
import com.synsenetwork.sunflower.client.render.post.PictureLook;
import com.synsenetwork.sunflower.client.render.warp.FrameWarp;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.scene.Scene;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Traces the world into vanilla's main colour and depth targets before vanilla draws overlays, hand, and HUD. A frame
 * goes from the {@link #scene} over the {@link #light} on it and the {@link #picture} of that to the {@link #output}.
 * Lives from client start to client stop. Render thread only, except for {@link #isEnabled} and what the parts say of
 * themselves.
 */
public final class SunflowerRenderer implements AutoCloseable {
    private static final long STATS_REFRESH_INTERVAL_NS = 250_000_000L;
    /** A field of view of 0.1°. A spyglass in vanilla's smallest shows 3°. */
    private static final float MAX_ZOOM = 1000;

    private static SunflowerRenderer instance;

    public final Gpu gpu = new Gpu();
    public final Scene scene = new Scene(this.gpu);
    public final Environment environment = new Environment(this.gpu, this.scene.textures);
    private final FrameUniforms uniforms = new FrameUniforms(this.gpu, this.scene, this.environment);
    private final EffectUniforms effects =
            new EffectUniforms(this.gpu, this.scene.textures, this.scene.entityLights);
    private final FrameTargets targets = new FrameTargets(this.gpu);
    private final SceneBindings bindings =
            new SceneBindings(this.gpu, this.uniforms, this.effects, this.scene, this.environment);
    private final Ngx ngx = new Ngx(this.gpu);
    private final HandCapture hands = new HandCapture(this.scene.dynamic);
    public final PhotoMode photoMode = new PhotoMode(this.gpu, this.bindings, this.uniforms.atmosphere());

    private final EnvironmentPasses environmentPasses =
            new EnvironmentPasses(this.gpu, this.bindings, this.uniforms, this.environment);
    public final PicturePasses picture = new PicturePasses(
            this.gpu, this.ngx, this.bindings, this.targets, this.photoMode, this.environment.weather);
    public final FrameOutput output =
            new FrameOutput(this.gpu, this.ngx, this.bindings, this.targets, this.picture);
    public final LightPasses light = new LightPasses(
            this.gpu, this.bindings, this.targets, this.environment.modSky, this.output.hands);
    private final PhotoFiles photoFiles = new PhotoFiles(this.gpu, this.output.hdr);
    public final ShaderPreparation shaderPreparation;

    private final FrameStatusTracker frameStatus = new FrameStatusTracker();
    /** Any will do until vanilla has one, as the loading screen hides that. */
    private final Matrix4f projection = new Matrix4f().setPerspective(1, 1, 1, 0.05F, true);
    private volatile boolean enabled = SunflowerConfig.HANDLER.instance().enabled;
    private RendererStats cachedStats;
    private long lastStatsUpdateNs;
    private boolean closed;

    private SunflowerRenderer(ShaderPreparation shaderPreparation) {
        this.shaderPreparation = shaderPreparation;
        shaderPreparation.track(this.gpu.pipelines);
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

    /** Whether this frame's hands are ours to draw, and not vanilla's. */
    public boolean tracesHands() {
        return this.hands.isActive() && this.isActive();
    }

    /**
     * Of the frame that comes next. The first one after the start of the game has a field of view of 0, and others can
     * have a tilt of 0 / 0 from damage that never happened. Rays can't start from there, and the pictures that build on
     * earlier ones would keep what comes of it. So such a frame gets the projection of the one before.
     */
    public void setProjection(Matrix4fc projection) {
        if (projection.isFinite() && projection.m11() < MAX_ZOOM) {
            this.projection.set(projection);
        }
    }

    /** Traces the frame outside any render pass once vanilla has cleared its main target. */
    public void render(RenderTarget target, LevelRenderState state, ModSky.Source modSkySource) {
        if (!this.isActive()) {
            return;
        }

        this.gpu.beginFrame();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        DebugView debugView = config.debugView;
        CameraRenderState camera = state.cameraRenderState;
        this.beginPicture(target, camera, debugView);
        PictureSettings settings = this.picture.settings();
        CameraView shown = CameraView.of(this.projection, camera);
        CameraView ahead = this.output.frameWarp.ahead(shown, camera);

        this.scene.beginFrame(state, this.photoMode.hiddenPlayer() == null, this.photoMode.playerTurnDegrees());
        this.effects.write(camera.pos, this.photoMode.timeMs());
        this.environment.beginFrame(state);
        this.hands.beginFrame(ahead, camera, target, !settings.isFinished());
        PictureLook look = this.photoMode.look(config);
        FrameView view = this.describeFrame(target, state, settings, ahead, look);

        // Outside of the frame's command buffers, as new images need commands of their own.
        this.targets.beginFrame(view);
        this.light.denoisers.beginFrame(view);
        this.picture.prepareImages(view, this.hands.area() != null || this.output.hdr.display.isHdr());
        this.output.prepareImages(
                target, view, debugView, this.hands.area(), this.scene.lights.heldLight() != null);
        this.environment.modSky.draw(modSkySource, state, view);

        TracedPicture traced = new TracedPicture(
                settings.isFinished() ? this.picture.image() : this.targets.image(Target.DEBUG),
                this.targets.image(Target.DEPTH), view.camera());
        this.output.show(target, camera, new FrameOutput.Picture(traced, view, look, shown, ahead), commands -> {
            this.gpu.profiler.begin(commands, config.debugInfo);
            this.scene.record(commands, view.wind(), camera.pos);
            this.bindings.write(this.targets);
            this.environmentPasses.record(commands, view);
            if (debugView == DebugView.WIREFRAME) {
                this.light.recordWireframe(commands);
                return;
            }

            this.light.record(commands, view, debugView);
            if (settings.isFinished()) {
                this.picture.record(commands, view, target);
            }
        });

        Consumer<Component> photoRequest = this.photoMode.takePhotoRequest();
        if (photoRequest != null) {
            this.photoFiles.save(traced, target.width * view.pictureScale(), target.height * view.pictureScale(),
                    photoRequest);
        }
        this.frameStatus.record(new FrameStatus(settings.tracedWidth(), settings.tracedHeight(),
                target.width, target.height, settings.upscaled() ? config.upscaler : null, config.upscaling,
                this.output.frameGenerator.lastGenerated(), debugView, 0));
    }

    /**
     * Settles how large the frame is traced and whether it is turned late. Views of a buffer skip post-processing, the
     * warp and generated frames, so that they show exact values.
     */
    private void beginPicture(RenderTarget target, CameraRenderState camera, DebugView debugView) {
        this.output.beginFrame(target, debugView, this.photoMode.isOpen());

        DebugView bufferView = debugView.bufferView();
        boolean showsBuffer = bufferView != DebugView.NONE;
        FrameWarp warp = this.output.frameWarp;
        this.picture.beginFrame(
                warp.tracedPixels(target.width, showsBuffer), warp.tracedPixels(target.height, showsBuffer),
                bufferView);
        warp.beginFrame(camera, showsBuffer);
    }

    /** Tells the shaders about the frame, and forgets what it can't be compared to. */
    private FrameView describeFrame(RenderTarget target, LevelRenderState state, PictureSettings settings,
                                    CameraView ahead, PictureLook look) {
        CameraView widened = ahead.widened(
                (float) settings.width() / target.width, (float) settings.height() / target.height);
        PhotoSample photo = this.photoMode.beginFrame(widened, settings, this.scene.revision());
        CameraView tracedFrom = this.photoMode.throughLens(widened, photo);
        // The margin of the traced picture doesn't count, as it changes the focal length by as much as the height.
        float pixelSpread = 2F * settings.height()
                / (this.projection.m11() * target.height * settings.tracedHeight());

        FrameWarp warp = this.output.frameWarp;
        int unusedX = warp.unusedMargin(target.width, settings.width(), settings.tracedWidth());
        int unusedY = warp.unusedMargin(target.height, settings.height(), settings.tracedHeight());
        FrameView view = this.uniforms.write(tracedFrom, pixelSpread, state, settings, look.exposure(), photo,
                unusedX, unusedY, this.light.denoisers.isAvailable());
        if (!view.hasHistory()) {
            this.resetFrameHistory();
        } else if (view.newMedium()) {
            // The light on its surfaces still holds.
            this.picture.resetHistory();
            this.output.resetPictureHistory();
        }
        return view;
    }

    /** Forgets the world. */
    public void releaseScene() {
        this.scene.clear();
        this.resetHistory();
    }

    /**
     * Keeps the next frame from being compared to the last one, which showed another world. Both parts hold positions
     * relative to the previous camera, so neither may forget it without the other.
     */
    public void resetHistory() {
        this.cachedStats = null;
        this.frameStatus.reset();
        this.scene.dynamic.clear();
        this.uniforms.resetHistory();
        this.environment.wakes.reset();
        this.resetFrameHistory();
    }

    private void resetFrameHistory() {
        this.light.denoisers.resetHistory();
        this.picture.resetHistory();
        this.output.resetHistory();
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
            this.output.release();
            this.picture.release();
            this.light.denoisers.releaseImages();
            this.environment.modSky.release();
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
        this.gpu.pipelines.reload(whenReloaded);
    }

    /** Between two frames, as one frame is drawn with the shaders of one reload. */
    public void pollShaderReload() {
        this.gpu.pipelines.poll();
    }

    /** How many times the images that frames are traced into have been made anew. For automated tests. */
    public int imageGeneration() {
        return this.targets.generation();
    }

    public DeviceReport deviceReport() {
        return new DeviceReport(this, this.gpu.apiVersion, this.light.denoisers.status(), this.ngx.sdkVersion());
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
                this.gpu.queryVramStats(),
                this.enabled,
                this.scene.sectionStats(),
                this.scene.distantTerrain.stats(),
                this.scene.foliage.stats(),
                this.scene.dynamic.stats(),
                this.scene.tlas.stats(),
                this.scene.lights.stats(),
                this.targets.imageBytes() + this.picture.imageBytes() + this.output.imageBytes()
                        + this.photoMode.exposure().imageBytes(),
                this.targets.reservoirBytes(),
                this.light.denoisers.stats(),
                this.gpu.mappedBuffers.stats(),
                this.output.frameWarp.stats(),
                this.output.framePresenter.stats(),
                this.frameStatus.status(),
                this.gpu.profiler.timings());
        this.lastStatsUpdateNs = now;
        return this.cachedStats;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.output.close();
        this.picture.close();
        this.light.close();
        this.environmentPasses.close();
        this.photoMode.close();
        // After the upscaler and the frame generator, whose features NGX has to release before it shuts down.
        this.ngx.close();
        this.bindings.close();
        this.targets.close();
        this.effects.close();
        this.uniforms.close();
        this.environment.close();
        this.scene.close();
        this.gpu.close();
    }
}
