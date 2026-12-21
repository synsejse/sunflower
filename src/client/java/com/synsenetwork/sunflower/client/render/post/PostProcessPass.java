package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Exposes the scene, adds bloom and smooths edges. Owns the FP16 pictures that the frame warp can turn, and the
 * scratch image that FXAA, the hands and display mapping use in turn. None of these sizes depend on the display format.
 */
public final class PostProcessPass implements AutoCloseable {
    private static final Binding UNIFORMS = Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
    private static final Binding IMAGE = Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
    private static final Binding SAMPLED = Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
    private static final Binding OUTPUT = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
    private static final Binding BUFFER = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);

    /** The shaders, in the order they run. */
    private enum Stage {
        /** Halves the scene into the pyramid's first level, with the bloom fog in it. */
        EXTRACT("post/bloom/bloom_extract_pass", UNIFORMS, IMAGE, IMAGE, IMAGE, OUTPUT),
        /** Blurs six levels of the pyramid, side by side into one image. */
        BLUR("post/bloom/bloom_blur_pass", SAMPLED, OUTPUT),
        /** Mixes these into the scene and applies exposure. */
        EXPOSE("post/post_expose_pass", UNIFORMS, IMAGE, IMAGE, IMAGE, SAMPLED, OUTPUT, BUFFER),
        /** Smooths the edges in that. */
        FXAA("post/fxaa_pass", SAMPLED, OUTPUT);

        private final String file;
        private final Binding[] bindings;

        Stage(String file, Binding... bindings) {
            this.file = file;
            this.bindings = bindings;
        }
    }

    /** {@code PostSettings} in {@code post_settings.slang}. */
    private static final int SETTINGS_BYTES = 32;

    // Fraction covered by the tiles in bloom_tiles.slang.
    private static final double TILES_WIDTH = 0.255;
    private static final double TILES_HEIGHT = 0.39;

    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;

    private final SunflowerVulkanContext ctx;
    private final long sampler;
    private final BloomDownsample bloom;
    private final SunflowerBuffer[] settings = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    /** Only {@code null} if it has failed to load. */
    private EyeAdaptation eyeAdaptation;
    /** The scene in half its size, in a quarter, and so on. All images are {@code null} until the first resize. */
    private SunflowerImage pyramid;
    private SunflowerImage tiles;
    private SunflowerImage scratch;
    private SunflowerImage picture;
    /** While the warp is on, the picture from the frame before this one. */
    private SunflowerImage previous;
    private boolean fxaa;
    private boolean closed;

    /** @throws RuntimeException if a shader fails to load, with everything created before it closed again */
    public PostProcessPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.bloom = new BloomDownsample(ctx, scene);
        this.sampler = ctx.createLinearSampler("post-processing");

        for (int i = 0; i < this.settings.length; i++) {
            this.settings[i] = SunflowerBuffer.hostVisible(
                    ctx, "post-processing settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }

        try {
            this.eyeAdaptation = new EyeAdaptation(ctx, scene);
            for (Stage stage : Stage.values()) {
                this.pipelines.put(stage, new ComputePipeline(ctx, stage.file, scene.descriptors, stage.bindings));
            }
        } catch (RuntimeException e) {
            this.close();
            throw e;
        }
    }

    /**
     * Readies the images for a frame. Outside of {@link #record}, as new ones need commands of their own.
     *
     * @return whether the images are new, so that none of them holds a previous frame
     */
    public boolean beginFrame(PictureSettings size, boolean fxaa, boolean warp) {
        this.fxaa = fxaa;
        int width = size.width();
        int height = size.height();
        boolean resized = this.picture == null || this.picture.width != width || this.picture.height != height;
        if (resized) {
            this.release();
        }

        if (warp && this.previous == null) {
            this.previous = new SunflowerImage(this.ctx, "exposed picture 1", PICTURE_FORMAT, width, height, USAGE);
        } else if (!warp && this.previous != null) {
            this.previous.close();
            this.previous = null;
        }
        if (!resized && warp) {
            SunflowerImage finished = this.picture;
            this.picture = this.previous;
            this.previous = finished;
        }
        boolean bloom = SunflowerConfig.HANDLER.instance().bloom;
        if (bloom && this.pyramid == null) {
            if (this.tiles != null) {
                this.tiles.close();
            }
            this.pyramid = new SunflowerImage(this.ctx, "bloom pyramid", VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32,
                    Math.max(width / 2, 1), Math.max(height / 2, 1), USAGE, new BloomPyramid(width, height).levels());
            this.tiles = new SunflowerImage(this.ctx, "bloom tiles", VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32,
                    (int) Math.ceil(Math.min(width, BloomPyramid.MAX_REFERENCE_WIDTH) * TILES_WIDTH),
                    (int) Math.ceil(Math.min(height, BloomPyramid.MAX_REFERENCE_HEIGHT) * TILES_HEIGHT), USAGE);
        } else if (!bloom && (this.pyramid != null || this.tiles == null)) {
            if (this.pyramid != null) {
                this.pyramid.close();
                this.pyramid = null;
                this.tiles.close();
            }
            this.tiles = new SunflowerImage(this.ctx, "unused bloom tiles",
                    VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32, 1, 1, USAGE);
        }

        if (!resized) {
            return false;
        }
        this.picture = new SunflowerImage(this.ctx, "exposed picture 0", PICTURE_FORMAT, width, height, USAGE);
        return true;
    }

    /** The SDR outline still has a binding for the unused HDR picture. */
    public void prepareScratch(boolean handsOrHdr) {
        int width = this.fxaa || handsOrHdr ? this.picture.width : 1;
        int height = this.fxaa || handsOrHdr ? this.picture.height : 1;
        if (this.scratch != null) {
            if (this.scratch.width == width && this.scratch.height == height) {
                return;
            }
            this.scratch.close();
        }
        this.scratch = new SunflowerImage(this.ctx, "picture scratch", PICTURE_FORMAT, width, height, USAGE);
    }

    /** Where {@link #record} puts this frame's exposed picture. The warp can read it for one more frame. */
    public SunflowerImage picture() {
        return this.picture;
    }

    /**
     * What {@link #record} exposes the picture by on top of the settings, as {@code post_expose_pass.slang} reads it.
     * Holds nothing in a frame without eye adaptation.
     */
    public SunflowerBuffer exposure() {
        return this.eyeAdaptation.exposure();
    }

    /**
     * The caller has to order what it does with the exposed picture after this.
     *
     * @param scene       the linear light to start from
     * @param shownWidth  width of the part the eye adapts to, excluding the margin for the warp
     * @param shownHeight height of that part
     */
    public void record(VkCommandBuffer cb, int frame, FrameTargets targets, SunflowerImage scene,
                       int shownWidth, int shownHeight) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.writeSettings(frame, config, shownWidth, shownHeight);
        if (config.eyeAdaptation) {
            this.eyeAdaptation.record(cb, frame, this.settings[frame], scene);
            // Bloom's first barrier also orders the exposure before the pass that uses it.
            if (!config.bloom) {
                this.ctx.barriers.computeToCompute(cb);
            }
            this.ctx.profiler.mark(cb, Section.POST, "eye adaptation");
        }
        if (config.bloom) {
            this.recordBloom(cb, frame, targets, scene);
        }

        ComputePipeline expose = this.pipelines.get(Stage.EXPOSE);
        this.bindScene(expose.descriptors, frame, targets, scene);
        expose.descriptors.image(4, this.tiles.view, this.sampler);
        expose.descriptors.image(5, this.fxaa ? this.scratch.view : this.picture.view, 0);
        expose.descriptors.buffer(6, this.eyeAdaptation.exposure());
        expose.dispatch(cb, frame, this.picture.width, this.picture.height);

        if (this.fxaa) {
            this.ctx.barriers.computeToCompute(cb);
            ComputePipeline fxaa = this.pipelines.get(Stage.FXAA);
            fxaa.descriptors.image(0, this.scratch.view, this.sampler);
            fxaa.descriptors.image(1, this.picture.view, 0);
            fxaa.dispatch(cb, frame, this.picture.width, this.picture.height);
        }
        this.ctx.profiler.mark(cb, Section.POST, "exposure and FXAA");
    }

    /** Halves and blurs the light into the six tiles that the exposure pass adds to the picture. */
    private void recordBloom(VkCommandBuffer cb, int frame, FrameTargets targets, SunflowerImage scene) {
        ComputePipeline extract = this.pipelines.get(Stage.EXTRACT);
        this.bindScene(extract.descriptors, frame, targets, scene);
        extract.descriptors.image(4, this.pyramid.levelView(0), 0);
        extract.dispatch(cb, frame, this.pyramid.width, this.pyramid.height);
        this.ctx.barriers.computeToCompute(cb);

        this.bloom.record(cb, frame, this.pyramid, this.sampler);

        ComputePipeline blur = this.pipelines.get(Stage.BLUR);
        blur.descriptors.image(0, this.pyramid.view, this.sampler);
        blur.descriptors.image(1, this.tiles.view, 0);
        blur.dispatch(cb, frame, this.tiles.width, this.tiles.height);
        this.ctx.barriers.computeToCompute(cb);
        this.ctx.profiler.mark(cb, Section.POST, "bloom");
    }

    private void writeSettings(int frame, SunflowerConfig config, int shownWidth, int shownHeight) {
        this.settings[frame].mapped()
                .putFloat(config.bloomStrength)
                .putInt(config.bloom ? 1 : 0)
                .putInt(config.bloom && config.bloomFog ? 1 : 0)
                .putFloat(config.eyeAdaptation ? config.eyeAdaptationStrength : 0)
                .putFloat((float) this.picture.width / shownWidth)
                .putFloat((float) this.picture.height / shownHeight)
                .putFloat(this.eyeAdaptation.nextFrame(config.eyeAdaptation));
    }

    /** The bindings of {@code post_settings.slang} and {@code post_scene.slang}. */
    private void bindScene(PassDescriptors descriptors, int frame, FrameTargets targets, SunflowerImage scene) {
        descriptors.buffer(0, this.settings[frame]);
        descriptors.image(1, scene.view, 0);
        descriptors.image(2, targets.image(Target.VIEW_Z).view, 0);
        descriptors.image(3, targets.image(Target.TRANSLUCENT_ADD).view, 0);
    }

    /** After FXAA, the hands may use this until display mapping takes it for the rest of the frame. */
    public SunflowerImage scratch() {
        return this.scratch;
    }

    public long imageBytes() {
        return this.images().mapToLong(image -> image.sizeBytes).sum();
    }

    private Stream<SunflowerImage> images() {
        return this.picture == null
                ? Stream.empty()
                : Stream.of(this.pyramid, this.tiles, this.scratch, this.picture, this.previous)
                        .filter(Objects::nonNull);
    }

    public void release() {
        this.images().forEach(SunflowerImage::close);
        this.picture = null;
        this.previous = null;
        this.scratch = null;
        this.pyramid = null;
        this.tiles = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
        this.bloom.close();
        this.pipelines.values().forEach(ComputePipeline::close);
        if (this.eyeAdaptation != null) {
            this.eyeAdaptation.close();
        }
        Arrays.stream(this.settings).forEach(SunflowerBuffer::close);
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
