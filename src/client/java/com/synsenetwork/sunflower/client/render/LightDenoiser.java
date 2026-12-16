package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.nrd.NrdDenoiser;
import com.synsenetwork.sunflower.client.nrd.NrdFrame;
import com.synsenetwork.sunflower.client.nrd.NrdLibrary;
import com.synsenetwork.sunflower.client.nrd.NrdMethod;
import com.synsenetwork.sunflower.client.nrd.NrdResource;
import com.synsenetwork.sunflower.client.nrd.RelaxSettings;
import com.synsenetwork.sunflower.client.render.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vk.VkContext;
import com.synsenetwork.sunflower.client.vk.VkImageAlloc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * Turns the noisy {@code DIFFUSE} and {@code SPECULAR} light into smooth images of its own, with NRD's RELAX. Only
 * takes memory for what is switched on.
 */
final class LightDenoiser implements AutoCloseable {
    /** @param bytes 0 while it is off */
    record Stats(boolean isAvailable, long bytes) {
    }

    /** What each smooth image is made from, and what NRD calls both. */
    private static final Map<Target, NrdResource> INPUTS = Map.of(
            Target.DIFFUSE, NrdResource.IN_DIFF_RADIANCE_HITDIST,
            Target.SPECULAR, NrdResource.IN_SPEC_RADIANCE_HITDIST);
    private static final Map<Target, NrdResource> OUTPUTS = Map.of(
            Target.DIFFUSE, NrdResource.OUT_DIFF_RADIANCE_HITDIST,
            Target.SPECULAR, NrdResource.OUT_SPEC_RADIANCE_HITDIST);

    /** How far back the averages reach. NRD counts frames, which would be more or less time at other frame rates. */
    private static final float HISTORY_SECONDS = 0.5f;
    private static final float FAST_HISTORY_SECONDS = 0.1f;
    private static final int MIN_FAST_HISTORY_FRAMES = 4;

    private static final float NS_PER_MS = 1_000_000;
    private static final float MS_PER_SECOND = 1000;
    private static final float INITIAL_FRAME_MS = MS_PER_SECOND / 60;
    /** Keeps a pause from counting as one very long frame, which would take seconds to smooth out again. */
    private static final float MAX_FRAME_MS = 100;
    private static final float SMOOTHING_SECONDS = 0.2f;

    private final VkContext ctx;
    private final @Nullable NrdLibrary library;
    /** {@code null} while there is nothing to denoise, as is the method. */
    private @Nullable NrdDenoiser nrd;
    private @Nullable NrdMethod method;
    private final Map<Target, VkImageAlloc> outputs = new EnumMap<>(Target.class);
    /** {@code null} if the next frame has nothing to go on. */
    private @Nullable CameraView previousView;
    private int frameIndex;
    private long lastFrameNs;
    private float smoothedFrameMs = INITIAL_FRAME_MS;
    private boolean closed;

    LightDenoiser(VkContext ctx) {
        this.ctx = ctx;

        NrdLibrary loaded = null;
        try {
            loaded = NrdLibrary.load();
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.error("Light stays noisy without NVIDIA's denoiser", e);
        }
        this.library = loaded;
    }

    /** Forgets the previous frames, as after a change of world. */
    void resetHistory() {
        this.previousView = null;
    }

    /** Readies pipelines and images for what a frame needs. Has to come before the frame's command buffer. */
    void beginFrame(FrameView view, int width, int height) {
        NrdMethod needed = this.method(view);
        if (needed != this.method) {
            this.closeDenoiser();
            this.method = needed;
            this.nrd = needed != null ? new NrdDenoiser(this.ctx, this.library, needed) : null;
        }
        if (this.nrd == null || !this.nrd.resize(width, height)) {
            return;
        }

        this.resetHistory();
        this.closeOutputs();
        for (Target target : INPUTS.keySet()) {
            if (target == Target.DIFFUSE ? view.denoisesDiffuse() : view.denoisesSpecular()) {
                String label = "denoised " + target.name().toLowerCase(Locale.ROOT);
                this.outputs.put(target, new VkImageAlloc(this.ctx, label,
                        VK14.VK_FORMAT_R16G16B16A16_SFLOAT, width, height,
                        VK14.VK_IMAGE_USAGE_STORAGE_BIT | VK14.VK_IMAGE_USAGE_SAMPLED_BIT));
            }
        }
    }

    private @Nullable NrdMethod method(FrameView view) {
        if (this.library == null || !view.denoisesDiffuse() && !view.denoisesSpecular()) {
            return null;
        }
        if (view.denoisesDiffuse() && view.denoisesSpecular()) {
            return NrdMethod.RELAX_DIFFUSE_SPECULAR;
        }
        return view.denoisesDiffuse() ? NrdMethod.RELAX_DIFFUSE : NrdMethod.RELAX_SPECULAR;
    }

    /**
     * Records the denoiser if there is one, and returns whether there was. The caller puts barriers before and after
     * it.
     */
    boolean record(VkCommandBuffer cb, int frame, FrameView view, FrameTargets targets) {
        if (this.nrd == null) {
            return false;
        }

        CameraView camera = view.camera();
        boolean restarts = this.previousView == null || view.timeJumped();
        CameraView previous = restarts ? camera : this.previousView;
        this.previousView = camera;
        this.frameIndex++;

        var images = new EnumMap<>(Map.of(
                NrdResource.IN_MV, targets.image(Target.MOTION_VECTORS),
                NrdResource.IN_NORMAL_ROUGHNESS, targets.image(Target.NORMAL_ROUGHNESS),
                NrdResource.IN_VIEWZ, targets.image(Target.VIEW_Z)));
        this.outputs.forEach((target, output) -> {
            images.put(INPUTS.get(target), targets.image(target));
            images.put(OUTPUTS.get(target), output);
        });

        var nrdFrame = new NrdFrame(
                camera.viewToNrdClip(), camera.worldToView(camera.camera()),
                previous.viewToNrdClip(), previous.worldToView(camera.camera()),
                this.frameIndex, this.frameMs(), restarts);
        float fps = MS_PER_SECOND / this.smoothedFrameMs;
        int fastFrames = Math.max(Math.round(FAST_HISTORY_SECONDS * fps), MIN_FAST_HISTORY_FRAMES);
        int frames = Math.clamp(Math.round(HISTORY_SECONDS * fps), fastFrames + 1, RelaxSettings.MAX_HISTORY_FRAMES);
        this.nrd.record(cb, frame, nrdFrame, new RelaxSettings(frames, fastFrames), images);
        this.ctx.profiler.mark(cb, "denoiser");
        return true;
    }

    /** What the rest of the frame has to read in place of some targets. */
    Map<Target, VkImageAlloc> outputs() {
        return this.outputs;
    }

    Stats stats() {
        long outputBytes = this.outputs.values().stream().mapToLong(image -> image.sizeBytes).sum();
        return new Stats(this.library != null, outputBytes + (this.nrd != null ? this.nrd.sizeBytes() : 0));
    }

    /** The milliseconds since the last frame. Also smooths them as {@code NRDSettings.h} recommends. */
    private float frameMs() {
        long now = System.nanoTime();
        float frameMs = Math.clamp((now - this.lastFrameNs) / NS_PER_MS, 0.1f, MAX_FRAME_MS);
        this.lastFrameNs = now;

        float smoothedFps = MS_PER_SECOND / this.smoothedFrameMs;
        this.smoothedFrameMs += (frameMs - this.smoothedFrameMs) / (1 + smoothedFps * SMOOTHING_SECONDS);
        return frameMs;
    }

    private void closeOutputs() {
        this.outputs.values().forEach(VkImageAlloc::close);
        this.outputs.clear();
    }

    private void closeDenoiser() {
        this.closeOutputs();
        if (this.nrd != null) {
            this.nrd.close();
        }
        this.nrd = null;
        this.method = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.closeDenoiser();
    }
}
