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
 * {@code HISTORY_TOLERANCE} finds an edge. SIGMA smooths {@code SUN_SHADOW} independently. Further instances of RELAX
 * smooth {@code LAYER_LIGHT} and {@code MIRROR_LIGHT}, which lie on surfaces of their own. Only takes memory for
 * what is switched on.
 */
public final class FrameDenoisers implements AutoCloseable {
    /** @param bytes 0 while it is off */
    public record Stats(boolean isAvailable, long bytes) {
    }

    /**
     * The images that say which surface the light of each pixel lies on.
     *
     * @param tolerance {@code null} if nothing says where the past of another surface will do
     */
    private record Guides(Target motion, Target normal, Target depth, @Nullable Target tolerance) {
        private static final Guides SURFACE = new Guides(
                Target.MOTION_VECTORS, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.HISTORY_TOLERANCE);
        private static final Guides LAYER = new Guides(
                Target.LAYER_MOTION, Target.LAYER_NORMAL, Target.LAYER_DEPTH, null);
        private static final Guides MIRROR = new Guides(
                Target.MIRROR_MOTION, Target.MIRROR_NORMAL, Target.MIRROR_DEPTH, null);
    }

    /** What each smooth image is made from, and what NRD calls both. */
    private static final Map<Target, NrdResource> INPUTS = Map.of(
            Target.LAYER_LIGHT, NrdResource.IN_DIFF_RADIANCE_HITDIST,
            Target.MIRROR_LIGHT, NrdResource.IN_DIFF_RADIANCE_HITDIST,
            Target.DIFFUSE, NrdResource.IN_DIFF_RADIANCE_HITDIST,
            Target.DIFFUSE_DIRECTION, NrdResource.IN_DIFF_SH1,
            Target.SPECULAR, NrdResource.IN_SPEC_RADIANCE_HITDIST,
            Target.SUN_SHADOW, NrdResource.IN_TRANSLUCENCY);
    private static final Map<Target, NrdResource> OUTPUTS = Map.of(
            Target.LAYER_LIGHT, NrdResource.OUT_DIFF_RADIANCE_HITDIST,
            Target.MIRROR_LIGHT, NrdResource.OUT_DIFF_RADIANCE_HITDIST,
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
    private final Denoiser light = new Denoiser(Guides.SURFACE);
    /** Smooths {@code SPECULAR} while {@link #light} is busy with where the diffuse light comes from. */
    private final Denoiser reflections = new Denoiser(Guides.SURFACE);
    private final Denoiser sunShadow = new Denoiser(Guides.SURFACE);
    private final Denoiser layerLight = new Denoiser(Guides.LAYER);
    private final Denoiser mirrorLight = new Denoiser(Guides.MIRROR);
    /** All of these. */
    private final List<Denoiser> denoisers = List.of(
            this.light, this.reflections, this.sunShadow, this.layerLight, this.mirrorLight);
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
        for (Denoiser denoiser : this.denoisers) {
            if (denoiser.method != null) {
                active.add(denoiser.method.label);
            }
        }
        return this.library.version + (active.isEmpty() ? " (idle)" : " (" + String.join(" + ", active) + ")");
    }

    /** Why there is nothing to denoise with, for the player, or {@code null} if there is. */
    public @Nullable String whyNot() {
        return this.failure;
    }

    /** Whether there is anything to denoise with. */
    public boolean isAvailable() {
        return this.library != null;
    }

    /** Forgets the previous frames, as after a change of world. */
    public void resetHistory() {
        this.denoisers.forEach(denoiser -> denoiser.previousView = null);
    }

    /**
     * Readies pipelines and images for what a frame needs. Has to come before the frame's command buffer. Raw frames
     * only take the light on layers and in mirrors: the picture blends that in once it is encoded for the display,
     * which would make noise darker. All else waits for the camera to move on.
     */
    public void beginFrame(FrameView view) {
        if (this.library == null) {
            return;
        }

        int width = view.picture().tracedWidth();
        int height = view.picture().tracedHeight();
        this.layerLight.prepare(view.layerLight() ? NrdMethod.RELAX_DIFFUSE : null, List.of(Target.LAYER_LIGHT),
                Target.LAYER_LIGHT.texels(width), Target.LAYER_LIGHT.texels(height));
        this.mirrorLight.prepare(view.mirrorLight() ? NrdMethod.RELAX_DIFFUSE : null, List.of(Target.MIRROR_LIGHT),
                Target.MIRROR_LIGHT.texels(width), Target.MIRROR_LIGHT.texels(height));
        if (view.isRaw()) {
            return;
        }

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
        this.sunShadow.prepare(
                view.softSunShadow() && !view.reconstructed() ? NrdMethod.SIGMA_SHADOW_TRANSLUCENCY : null,
                List.of(Target.SUN_SHADOW), width, height);
    }

    /**
     * Records the denoisers that {@link #beginFrame} has readied. They don't depend on each other, so the GPU may
     * overlap them. The caller puts barriers before and after them.
     */
    public void record(VkCommandBuffer cb, int frame, FrameView view, FrameTargets targets) {
        if (this.library == null) {
            return;
        }

        float fps = view.smoothedFps();
        int fastFrames = Math.clamp(Math.round(FAST_HISTORY_SECONDS * fps),
                MIN_FAST_HISTORY_FRAMES, NrdRelaxSettings.MAX_HISTORY_FRAMES - 1);
        int frames = Math.clamp(Math.round(HISTORY_SECONDS * fps),
                fastFrames + 1, NrdRelaxSettings.MAX_HISTORY_FRAMES);
        NrdRelaxSettings relax = new NrdRelaxSettings(frames, fastFrames);

        if (!view.isRaw()) {
            this.sunShadow.record(
                    cb, frame, view, new NrdSigmaSettings(NrdSigmaSettings.MAX_HISTORY_FRAMES), targets, false);
            this.ctx.profiler.mark(cb, Section.DENOISING, "shadow denoiser");
            this.light.record(cb, frame, view, relax, targets, view.lightChanges());
            this.reflections.record(cb, frame, view, relax, targets, view.lightChanges());
            this.ctx.profiler.mark(cb, Section.DENOISING, "denoiser");
        }
        this.layerLight.record(cb, frame, view, relax, targets, false);
        this.mirrorLight.record(cb, frame, view, relax, targets, false);
        this.ctx.profiler.mark(cb, Section.DENOISING, "layer denoiser");
    }

    /** What the rest of the frame has to read in place of some targets. */
    public Map<Target, SunflowerImage> outputs(FrameView view) {
        Map<Target, SunflowerImage> all = new EnumMap<>(Target.class);
        for (Denoiser denoiser : view.isRaw() ? List.of(this.layerLight, this.mirrorLight) : this.denoisers) {
            all.putAll(denoiser.outputs);
        }
        return all;
    }

    /** Keep the compiled pipelines when switching back to vanilla. */
    public void releaseImages() {
        this.denoisers.forEach(Denoiser::releaseImages);
    }

    public Stats stats() {
        return new Stats(this.isAvailable(), this.denoisers.stream().mapToLong(Denoiser::sizeBytes).sum());
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.denoisers.forEach(Denoiser::close);
    }

    /** One of NRD's denoisers with the images it returns, or neither while there is nothing for it to do. */
    private final class Denoiser implements AutoCloseable {
        private final Guides guides;
        private final Map<Target, SunflowerImage> outputs = new EnumMap<>(Target.class);
        private @Nullable NrdMethod method;
        /** {@code null} together with the method. */
        private @Nullable NrdDenoiser nrd;
        /** Of the last frame that it recorded, {@code null} if the next one has nothing to go on. */
        private @Nullable FrameView previousView;
        private int frameIndex;

        Denoiser(Guides guides) {
            this.guides = guides;
        }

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

            this.previousView = null;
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

        /** @param hasConfidence whether {@code Target.LIGHT_CONFIDENCE} says how much of the past to keep */
        void record(VkCommandBuffer cb, int frame, FrameView view, NrdSettings settings, FrameTargets targets,
                    boolean hasConfidence) {
            if (this.nrd == null) {
                return;
            }

            // Each method takes from these what it needs.
            Map<NrdResource, SunflowerImage> images = new EnumMap<>(Map.of(
                    NrdResource.IN_MV, targets.image(this.guides.motion),
                    NrdResource.IN_NORMAL_ROUGHNESS, targets.image(this.guides.normal),
                    NrdResource.IN_VIEWZ, targets.image(this.guides.depth),
                    NrdResource.IN_PENUMBRA, targets.image(Target.SUN_PENUMBRA),
                    // One for both: what changes the light of emissive blocks changes their highlights too.
                    NrdResource.IN_DIFF_CONFIDENCE, targets.image(Target.LIGHT_CONFIDENCE),
                    NrdResource.IN_SPEC_CONFIDENCE, targets.image(Target.LIGHT_CONFIDENCE)));
            if (this.guides.tolerance != null) {
                images.put(NrdResource.IN_DISOCCLUSION_THRESHOLD_MIX, targets.image(this.guides.tolerance));
            }
            this.outputs.forEach((target, output) -> {
                images.put(INPUTS.get(target), targets.image(target));
                images.put(OUTPUTS.get(target), output);
            });
            if (this.method == NrdMethod.RELAX_DIFFUSE_SH) {
                images.put(NrdResource.IN_DIFF_SH0, images.get(NrdResource.IN_DIFF_RADIANCE_HITDIST));
                images.put(NrdResource.OUT_DIFF_SH0, images.get(NrdResource.OUT_DIFF_RADIANCE_HITDIST));
            }

            this.nrd.record(cb, frame, this.nrdFrame(view, hasConfidence), settings, images);
            this.previousView = view;
        }

        private NrdFrame nrdFrame(FrameView view, boolean hasConfidence) {
            boolean restarts = this.previousView == null || !view.hasHistory();
            FrameView previous = restarts ? view : this.previousView;
            CameraView camera = view.camera();
            CameraView previousCamera = previous.camera();
            return new NrdFrame(
                    camera.viewToNrdClip(), camera.worldToView(camera.camera()),
                    previousCamera.viewToNrdClip(), previousCamera.worldToView(camera.camera()),
                    view.jitter(), previous.jitter(), ++this.frameIndex, view.frameMs(), restarts, hasConfidence,
                    this.guides.tolerance != null);
        }

        long sizeBytes() {
            long outputBytes = this.outputs.values().stream().mapToLong(image -> image.sizeBytes).sum();
            return outputBytes + (this.nrd != null ? this.nrd.sizeBytes() : 0);
        }

        void releaseImages() {
            this.previousView = null;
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
