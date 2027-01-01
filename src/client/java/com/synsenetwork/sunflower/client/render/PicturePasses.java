package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.environment.WeatherColumns;
import com.synsenetwork.sunflower.client.render.environment.WeatherPass;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.render.photo.PhotoMode;
import com.synsenetwork.sunflower.client.render.post.PostProcessPass;
import com.synsenetwork.sunflower.client.render.post.TemporalAntiAliasingPass;
import com.synsenetwork.sunflower.client.render.upscale.Upscaler;
import org.jspecify.annotations.Nullable;

/**
 * Makes an exposed picture of the light that {@link LightPasses} have found: upscales or smooths it, lets it rain,
 * averages long exposures and adds what a camera does to a picture. Debug views of a buffer skip all of that.
 */
public final class PicturePasses implements AutoCloseable {
    public final Upscaler upscaler;
    private final FrameTargets targets;
    private final PhotoMode photoMode;
    private final WeatherColumns columns;
    private final TemporalAntiAliasingPass temporalAntiAliasing;
    private final WeatherPass weather;
    private final PostProcessPass post;
    private @Nullable PictureSettings settings;

    PicturePasses(Gpu gpu, Ngx ngx, SceneBindings bindings, FrameTargets targets, PhotoMode photoMode,
                  WeatherColumns columns) {
        this.upscaler = new Upscaler(gpu, ngx);
        this.targets = targets;
        this.photoMode = photoMode;
        this.columns = columns;
        this.temporalAntiAliasing = new TemporalAntiAliasingPass(gpu, bindings);
        this.weather = new WeatherPass(gpu, bindings);
        this.post = new PostProcessPass(gpu, bindings);
    }

    /**
     * Readies the upscaler, which decides how large the frame is traced.
     *
     * @param width      of the picture, with the margin for the frame warp
     * @param bufferView {@link DebugView#bufferView}, which shows exact values
     */
    void beginFrame(int width, int height, DebugView bufferView) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        boolean showsBuffer = bufferView != DebugView.NONE;
        this.upscaler.beginFrame(config.upscaler, showsBuffer ? null : config.upscaling, width, height);

        boolean upscales = this.upscaler.isActive();
        this.settings = new PictureSettings(
                upscales ? this.upscaler.tracedWidth() : width, upscales ? this.upscaler.tracedHeight() : height,
                width, height, upscales, this.upscaler.denoises(), config.frameWarp && !showsBuffer, bufferView);
    }

    /** How large the frame is traced and what makes its picture, settled by {@link #beginFrame}. */
    PictureSettings settings() {
        return this.settings;
    }

    /**
     * Outside of the frame's command buffers, as new images need commands of their own.
     *
     * @param needsScratch whether anyone borrows {@link #scratch}
     */
    void prepareImages(FrameView view, boolean needsScratch) {
        PictureSettings settings = view.picture();
        if (this.photoMode.isOpen()) {
            this.photoMode.exposure().resize(
                    settings.width(), settings.height(), this.photoMode.settings().photoScale);
        }
        this.weather.beginFrame(view, this.columns);
        this.post.beginFrame(settings, view.pictureScale(), needsScratch);
    }

    /** @param target vanilla's, which is as large as the display */
    void record(GpuCommands commands, FrameView view, RenderTarget target) {
        SunflowerImage scene = this.targets.sceneLight();
        if (view.picture().upscaled() && view.photo() == null) {
            // Orders itself.
            scene = this.upscaler.record(commands, this.targets, view);
        } else {
            commands.barriers.computeToCompute();
        }
        if (view.antiAliases()) {
            this.temporalAntiAliasing.record(commands, this.targets);
            commands.barriers.computeToCompute();
            scene = this.targets.image(Target.ANTI_ALIASED);
        }
        if (this.weather.isNeeded()) {
            this.weather.record(commands, view, this.targets, scene, this.columns);
            commands.barriers.computeToCompute();
            scene = this.weather.picture();
        }
        if (this.photoMode.isOpen()) {
            this.photoMode.exposure().record(commands, scene, view.photo());
            commands.barriers.computeToCompute();
            scene = this.photoMode.exposure().picture(view.pictureScale());
        }
        this.post.record(commands, this.targets, scene,
                target.width * view.pictureScale(), target.height * view.pictureScale());
    }

    /** The finished picture of the frame. */
    SunflowerImage image() {
        return this.post.picture();
    }

    /** See {@link PostProcessPass#exposure}. */
    SunflowerBuffer exposure() {
        return this.post.exposure();
    }

    /** See {@link PostProcessPass#scratch}. */
    SunflowerImage scratch() {
        return this.post.scratch();
    }

    /** Keeps the next picture from going on from those before it. */
    void resetHistory() {
        this.upscaler.resetHistory();
    }

    long imageBytes() {
        return this.upscaler.imageBytes() + this.weather.imageBytes() + this.post.imageBytes();
    }

    /** Frees everything that is as large as the screen. The pipelines stay. */
    void release() {
        this.upscaler.release();
        this.weather.release();
        this.post.release();
    }

    @Override
    public void close() {
        this.upscaler.close();
        this.temporalAntiAliasing.close();
        this.weather.close();
        this.post.close();
    }
}
