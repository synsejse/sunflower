package com.synsenetwork.sunflower.client.render.lighting;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.nrd.NrdDenoiser;
import com.synsenetwork.sunflower.client.nrd.NrdFrame;
import com.synsenetwork.sunflower.client.nrd.NrdLibrary;
import com.synsenetwork.sunflower.client.nrd.NrdMethod;
import com.synsenetwork.sunflower.client.nrd.NrdRelaxSettings;
import com.synsenetwork.sunflower.client.nrd.NrdResource;
import com.synsenetwork.sunflower.client.nrd.NrdSettings;
import com.synsenetwork.sunflower.client.nrd.NrdSigmaSettings;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns noisy light into smooth images of its own with NVIDIA's NRD. RELAX smooths {@code DIFFUSE} and
 * {@code SPECULAR}, keeping less history where {@code LIGHT_CONFIDENCE} says that the light has changed, and more where
 * {@code HISTORY_TOLERANCE} finds an edge. SIGMA smooths {@code SUN_SHADOW} independently. Only takes memory for
 * what is switched on.
 */
public final class FrameDenoisers implements AutoCloseable {
    /** @param bytes 0 while it is off */
    public record Stats(boolean isAvailable, long bytes) {
    }

    /** What each smooth image is made from, and what NRD calls both. */
    private static final Map<Target, NrdResource> INPUTS = Map.of(
            Target.DIFFUSE, NrdResource.IN_DIFF_RADIANCE_HITDIST,
            Target.DIFFUSE_DIRECTION, NrdResource.IN_DIFF_SH1,
            Target.SPECULAR, NrdResource.IN_SPEC_RADIANCE_HITDIST,
            Target.SUN_SHADOW, NrdResource.IN_TRANSLUCENCY);
    private static final Map<Target, NrdResource> OUTPUTS = Map.of(
            Target.DIFFUSE, NrdResource.OUT_DIFF_RADIANCE_HITDIST,
            Target.DIFFUSE_DIRECTION, NrdResource.OUT_DIFF_SH1,
            Target.SPECULAR, NrdResource.OUT_SPEC_RADIANCE_HITDIST,
            Target.SUN_SHADOW, NrdResource.OUT_SHADOW_TRANSLUCENCY);

    /** How far back the averages reach. NRD counts frames, which would be more or less time at other frame rates. */
    private static final float HISTORY_SECONDS = 1;
    private static final float FAST_HISTORY_SECONDS = 0.1f;
    private static final int MIN_FAST_HISTORY_FRAMES = 4;

    private final SunflowerVulkanContext ctx;
    private final @Nullable NrdLibrary library;
    private final @Nullable String failure;
    private final Denoiser light = new Denoiser();
    /** Smooths {@code SPECULAR} while {@link #light} is busy with where the diffuse light comes from. */
    private final Denoiser reflections = new Denoiser();
    private final Denoiser sunShadow = new Denoiser();
    /** {@code null} if the next frame has nothing to go on. */
    private @Nullable FrameView previousView;
    private int frameIndex;
    private boolean closed;

    public FrameDenoisers(SunflowerVulkanContext ctx) {
        this.ctx = ctx;

        NrdLibrary loaded = null;
        String problem = null;
        try {
            loaded = NrdLibrary.load();
        } catch (IllegalStateException e) {
            problem = e.getMessage();
            Sunflower.LOGGER.error("Light stays noisy without NVIDIA's denoiser", e);
        }
        this.library = loaded;
        this.failure = problem;
    }

    public String status() {
        if (this.library == null) {
            return "Unavailable (" + this.failure + ")";
        }
        List<String> active = new ArrayList<>();
        if (this.light.method != null) {
            active.add(this.light.method.label);
        }
        if (this.reflections.method != null) {
            active.add(this.reflections.method.label);
        }
        if (this.sunShadow.method != null) {
            active.add(this.sunShadow.method.label);
        }
        return this.library.version + (active.isEmpty() ? " (idle)" : " (" + String.join(" + ", active) + ")");
    }

    /** Whether there is anything to denoise with. */
    public boolean isAvailable() {
        return this.library != null;
    }

    /** Forgets the previous frames, as after a change of world. */
    public void resetHistory() {
        this.previousView = null;
    }

    /** Readies pipelines and images for what a frame needs. Has to come before the frame's command buffer. */
    public void beginFrame(FrameView view) {
        if (this.library == null) {
            return;
        }

        int width = view.picture().tracedWidth();
        int height = view.picture().tracedHeight();
        if (view.smoothRelief()) {
            this.light.prepare(NrdMethod.RELAX_DIFFUSE_SH, List.of(Target.DIFFUSE, Target.DIFFUSE_DIRECTION),
                    width, height);
        } else if (view.denoisesDiffuse() && view.denoisesSpecular()) {
            this.light.prepare(NrdMethod.RELAX_DIFFUSE_SPECULAR, List.of(Target.DIFFUSE, Target.SPECULAR),
                    width, height);
        } else if (view.denoisesDiffuse()) {
            this.light.prepare(NrdMethod.RELAX_DIFFUSE, List.of(Target.DIFFUSE), width, height);
        } else if (view.denoisesSpecular()) {
            this.light.prepare(NrdMethod.RELAX_SPECULAR, List.of(Target.SPECULAR), width, height);
        } else {
            this.light.prepare(null, List.of(), width, height);
        }
        this.reflections.prepare(view.smoothRelief() && view.denoisesSpecular() ? NrdMethod.RELAX_SPECULAR : null,
                List.of(Target.SPECULAR), width, height);
        this.sunShadow.prepare(view.softSunShadow() ? NrdMethod.SIGMA_SHADOW_TRANSLUCENCY : null,
                List.of(Target.SUN_SHADOW), width, height);
    }

    /**
     * Records the denoisers if there are any, and returns whether there were. The caller puts barriers before and after
     * them.
     */
    public boolean record(VkCommandBuffer cb, int frame, FrameView view, FrameTargets targets) {
        if (this.light.nrd == null && this.sunShadow.nrd == null) {
            return false;
        }

        boolean restarts = this.previousView == null || !view.hasHistory();
        FrameView previous = restarts ? view : this.previousView;
        this.previousView = view;
        this.frameIndex++;

        // They don't depend on each other, so the GPU may overlap them.
        if (this.sunShadow.nrd != null) {
            NrdFrame nrdFrame = this.nrdFrame(view, previous, restarts || this.sunShadow.isNew, false);
            NrdSigmaSettings settings = new NrdSigmaSettings(NrdSigmaSettings.MAX_HISTORY_FRAMES);
            this.sunShadow.record(cb, frame, nrdFrame, settings, targets);
            this.ctx.profiler.mark(cb, Section.DENOISING, "shadow denoiser");
        }
        if (this.light.nrd != null) {
            float fps = view.smoothedFps();
            int fastFrames = Math.clamp(Math.round(FAST_HISTORY_SECONDS * fps),
                    MIN_FAST_HISTORY_FRAMES, NrdRelaxSettings.MAX_HISTORY_FRAMES - 1);
            int frames = Math.clamp(Math.round(HISTORY_SECONDS * fps),
                    fastFrames + 1, NrdRelaxSettings.MAX_HISTORY_FRAMES);
            NrdRelaxSettings settings = new NrdRelaxSettings(frames, fastFrames);
            for (Denoiser denoiser : List.of(this.light, this.reflections)) {
                if (denoiser.nrd != null) {
                    NrdFrame nrdFrame = this.nrdFrame(view, previous, restarts || denoiser.isNew, view.lightChanges());
                    denoiser.record(cb, frame, nrdFrame, settings, targets);
                }
            }
            this.ctx.profiler.mark(cb, Section.DENOISING, "denoiser");
        }
        return true;
    }

    private NrdFrame nrdFrame(FrameView view, FrameView previous, boolean restarts, boolean hasConfidence) {
        CameraView camera = view.camera();
        CameraView previousCamera = previous.camera();
        return new NrdFrame(
                camera.viewToNrdClip(), camera.worldToView(camera.camera()),
                previousCamera.viewToNrdClip(), previousCamera.worldToView(camera.camera()),
                view.jitter(), previous.jitter(), this.frameIndex, view.frameMs(), restarts, hasConfidence);
    }

    /** What the rest of the frame has to read in place of some targets. */
    public Map<Target, SunflowerImage> outputs() {
        Map<Target, SunflowerImage> all = new EnumMap<>(this.light.outputs);
        all.putAll(this.reflections.outputs);
        all.putAll(this.sunShadow.outputs);
        return all;
    }

    /** Keep the compiled pipelines when switching back to vanilla. */
    public void releaseImages() {
        this.resetHistory();
        this.light.releaseImages();
        this.reflections.releaseImages();
        this.sunShadow.releaseImages();
    }

    public Stats stats() {
        return new Stats(this.isAvailable(), this.light.sizeBytes() + this.reflections.sizeBytes()
                + this.sunShadow.sizeBytes());
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.light.close();
        this.reflections.close();
        this.sunShadow.close();
    }

    /** One of NRD's denoisers with the images it returns, or neither while there is nothing for it to do. */
    private final class Denoiser implements AutoCloseable {
        private final Map<Target, SunflowerImage> outputs = new EnumMap<>(Target.class);
        private @Nullable NrdMethod method;
        /** {@code null} together with the method. */
        private @Nullable NrdDenoiser nrd;
        /** Whether its images hold nothing yet. */
        private boolean isNew;

        void prepare(@Nullable NrdMethod needed, List<Target> targets, int width, int height) {
            if (needed != this.method) {
                this.close();
                this.method = needed;
                this.nrd = needed != null
                        ? new NrdDenoiser(FrameDenoisers.this.ctx, FrameDenoisers.this.library, needed)
                        : null;
            }
            if (this.nrd == null || !this.nrd.resize(width, height)) {
                return;
            }

            this.isNew = true;
            this.closeOutputs();
            for (Target target : targets) {
                String label = "denoised " + target.name().toLowerCase(Locale.ROOT);
                // SIGMA keeps square roots of shares, for which 8 bits are enough.
                int format = target == Target.SUN_SHADOW
                        ? VK14.VK_FORMAT_R8G8B8A8_UNORM
                        : VK14.VK_FORMAT_R16G16B16A16_SFLOAT;
                this.outputs.put(target, new SunflowerImage(FrameDenoisers.this.ctx, label, format, width, height,
                        VK14.VK_IMAGE_USAGE_STORAGE_BIT | VK14.VK_IMAGE_USAGE_SAMPLED_BIT));
            }
        }

        void record(VkCommandBuffer cb, int frame, NrdFrame nrdFrame, NrdSettings settings, FrameTargets targets) {
            // Each method takes from these what it needs.
            Map<NrdResource, SunflowerImage> images = new EnumMap<>(Map.of(
                    NrdResource.IN_MV, targets.image(Target.MOTION_VECTORS),
                    NrdResource.IN_NORMAL_ROUGHNESS, targets.image(Target.NORMAL_ROUGHNESS),
                    NrdResource.IN_VIEWZ, targets.image(Target.VIEW_Z),
                    NrdResource.IN_PENUMBRA, targets.image(Target.SUN_PENUMBRA),
                    NrdResource.IN_DISOCCLUSION_THRESHOLD_MIX, targets.image(Target.HISTORY_TOLERANCE),
                    // One for both: what changes the light of emissive blocks changes their highlights too.
                    NrdResource.IN_DIFF_CONFIDENCE, targets.image(Target.LIGHT_CONFIDENCE),
                    NrdResource.IN_SPEC_CONFIDENCE, targets.image(Target.LIGHT_CONFIDENCE)));
            this.outputs.forEach((target, output) -> {
                images.put(INPUTS.get(target), targets.image(target));
                images.put(OUTPUTS.get(target), output);
            });
            if (this.method == NrdMethod.RELAX_DIFFUSE_SH) {
                images.put(NrdResource.IN_DIFF_SH0, images.get(NrdResource.IN_DIFF_RADIANCE_HITDIST));
                images.put(NrdResource.OUT_DIFF_SH0, images.get(NrdResource.OUT_DIFF_RADIANCE_HITDIST));
            }

            this.nrd.record(cb, frame, nrdFrame, settings, images);
            this.isNew = false;
        }

        long sizeBytes() {
            long outputBytes = this.outputs.values().stream().mapToLong(image -> image.sizeBytes).sum();
            return outputBytes + (this.nrd != null ? this.nrd.sizeBytes() : 0);
        }

        void releaseImages() {
            this.closeOutputs();
            if (this.nrd != null) {
                this.nrd.releaseImages();
            }
        }

        private void closeOutputs() {
            this.outputs.values().forEach(SunflowerImage::close);
            this.outputs.clear();
        }

        /** Can be {@link #prepare}d again. */
        @Override
        public void close() {
            this.closeOutputs();
            if (this.nrd != null) {
                this.nrd.close();
            }
            this.nrd = null;
            this.method = null;
        }
    }
}
