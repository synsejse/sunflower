package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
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
 * Turns the scene's linear light into the finished picture: adapts to its brightness, adds bloom, maps it to the
 * display, grades its colors, smooths its edges, sharpens it and darkens its corners. Owns every image from the scene's
 * light on.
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
        /** Halves one level of the pyramid into the next. */
        DOWNSAMPLE("post/bloom/bloom_downsample_pass", SAMPLED, OUTPUT),
        /** Blurs six levels of the pyramid, side by side into one image. */
        BLUR("post/bloom/bloom_blur_pass", SAMPLED, OUTPUT),
        /** Mixes these into the scene and maps it to the display. */
        GRADE("post/post_grade_pass", UNIFORMS, IMAGE, IMAGE, IMAGE, SAMPLED, OUTPUT, BUFFER),
        /** Smooths the edges in that. */
        FXAA("post/fxaa_pass", SAMPLED, OUTPUT),
        /** Sharpens, darkens the corners and dithers. */
        FINAL("post/post_final_pass", UNIFORMS, SAMPLED, OUTPUT);

        private final String file;
        private final Binding[] bindings;

        Stage(String file, Binding... bindings) {
            this.file = file;
            this.bindings = bindings;
        }
    }

    /** {@code PostSettings} in {@code post_settings.slang}. */
    private static final int SETTINGS_BYTES = 48;

    // Fraction covered by the tiles in bloom_tiles.slang.
    private static final double TILES_WIDTH = 0.255;
    private static final double TILES_HEIGHT = 0.39;

    /** Complementary's default, which makes up for what its temporal anti-aliasing softens. */
    private static final float SHARPENING_AFTER_TAA = 5;
    /** Halved as Complementary does, as more would bring out jagged edges. An upscaler's picture needs no more either. */
    private static final float SHARPENING = 2.5f;

    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
    private static final int LIGHT_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;

    private final SunflowerVulkanContext ctx;
    private final long sampler;
    private final SunflowerBuffer[] settings = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    /** Only {@code null} if it has failed to load. */
    private EyeAdaptation eyeAdaptation;
    /** The scene in half its size, in a quarter, and so on. All images are {@code null} until the first resize. */
    private SunflowerImage pyramid;
    private SunflowerImage tiles;
    private SunflowerImage graded;
    private SunflowerImage antiAliased;
    private SunflowerImage display;
    /** The two take turns, so that the last frame's picture outlives the next one. */
    private SunflowerImage previousDisplay;
    /** How many times paper white the picture may get on an HDR display, which {@link #display} is FP16 for. Else 0. */
    private float headroom;
    private boolean closed;

    /** @throws RuntimeException if a shader fails to load, with everything created before it closed again */
    public PostProcessPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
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
     * @param headroom see {@code HdrOutput.beginFrame}
     * @return whether the images are new, so that none of them holds a previous frame
     */
    public boolean beginFrame(int width, int height, boolean fxaa, boolean warp, float headroom) {
        // Colors brighter than paper white need more than 8 bits.
        int displayFormat = headroom > 0 ? LIGHT_FORMAT : VK12.VK_FORMAT_R8G8B8A8_UNORM;
        boolean resized = this.display == null || this.display.width != width || this.display.height != height
                || this.display.format != displayFormat;
        this.headroom = headroom;
        if (resized) {
            this.release();
        }
        if (fxaa && this.antiAliased == null) {
            this.antiAliased = new SunflowerImage(this.ctx, "anti-aliased picture", LIGHT_FORMAT, width, height, USAGE);
        } else if (!fxaa && this.antiAliased != null) {
            this.antiAliased.close();
            this.antiAliased = null;
        }

        if (warp && this.previousDisplay == null) {
            this.previousDisplay = this.createDisplay(1, width, height, displayFormat);
        } else if (!warp && this.previousDisplay != null) {
            this.previousDisplay.close();
            this.previousDisplay = null;
        }
        if (!resized && warp) {
            SunflowerImage finished = this.display;
            this.display = this.previousDisplay;
            this.previousDisplay = finished;
        }
        if (!resized) {
            return false;
        }

        this.pyramid = new SunflowerImage(this.ctx, "bloom pyramid", LIGHT_FORMAT, Math.max(width / 2, 1),
                Math.max(height / 2, 1), USAGE, new BloomPyramid(width, height).levels());

        this.tiles = new SunflowerImage(this.ctx, "bloom tiles", LIGHT_FORMAT,
                (int) Math.ceil(Math.min(width, BloomPyramid.MAX_REFERENCE_WIDTH) * TILES_WIDTH),
                (int) Math.ceil(Math.min(height, BloomPyramid.MAX_REFERENCE_HEIGHT) * TILES_HEIGHT), USAGE);
        this.graded = new SunflowerImage(this.ctx, "graded picture", LIGHT_FORMAT, width, height, USAGE);
        this.display = this.createDisplay(0, width, height, displayFormat);
        return true;
    }

    private SunflowerImage createDisplay(int index, int width, int height, int format) {
        return new SunflowerImage(this.ctx, "finished picture " + index, format, width, height,
                USAGE | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
    }

    /** Where {@link #record} puts this frame's finished picture. It stays there for the next frame, too. */
    public SunflowerImage display() {
        return this.display;
    }

    /**
     * What {@link #record} exposes the picture by on top of the settings, as {@code post_grade_pass.slang} reads it.
     * Holds nothing in a frame without eye adaptation.
     */
    public SunflowerBuffer exposure() {
        return this.eyeAdaptation.exposure();
    }

    /**
     * The caller has to order what it does with the finished picture after this.
     *
     * @param scene       the linear light to start from
     * @param upscaled    whether an upscaler made the scene, which has smoothed every edge by then: FXAA would only
     *                    blur what it has just made out, and there is no TAA to sharpen against
     * @param shownWidth  how much of the middle the display shows, in pixels. It gets the dark corners.
     * @param shownHeight the same upwards
     */
    public void record(VkCommandBuffer cb, int frame, FrameTargets targets, SunflowerImage scene, boolean upscaled,
                       int shownWidth, int shownHeight) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.writeSettings(frame, config, upscaled, shownWidth, shownHeight);
        if (config.eyeAdaptation) {
            this.eyeAdaptation.record(cb, frame, this.settings[frame], scene);
            this.ctx.barriers.computeToCompute(cb);
            this.ctx.profiler.mark(cb, Section.POST, "eye adaptation");
        }
        if (config.bloom) {
            this.recordBloom(cb, frame, targets, scene);
        }

        ComputePipeline grade = this.pipelines.get(Stage.GRADE);
        this.bindScene(grade.descriptors, frame, targets, scene);
        grade.descriptors.image(4, this.tiles.view, this.sampler);
        grade.descriptors.image(5, this.graded.view, 0);
        grade.descriptors.buffer(6, this.eyeAdaptation.exposure());
        grade.dispatch(cb, frame, this.graded.width, this.graded.height);
        this.ctx.barriers.computeToCompute(cb);

        SunflowerImage finished = this.graded;
        if (this.antiAliased != null) {
            ComputePipeline fxaa = this.pipelines.get(Stage.FXAA);
            fxaa.descriptors.image(0, this.graded.view, this.sampler);
            fxaa.descriptors.image(1, this.antiAliased.view, 0);
            fxaa.dispatch(cb, frame, this.antiAliased.width, this.antiAliased.height);
            this.ctx.barriers.computeToCompute(cb);
            finished = this.antiAliased;
        }

        ComputePipeline last = this.pipelines.get(Stage.FINAL);
        last.descriptors.buffer(0, this.settings[frame]);
        last.descriptors.image(1, finished.view, this.sampler);
        last.descriptors.image(2, this.display.view, 0);
        last.dispatch(cb, frame, this.display.width, this.display.height);
        this.ctx.profiler.mark(cb, Section.POST, "color grading");
    }

    private void recordBloom(VkCommandBuffer cb, int frame, FrameTargets targets, SunflowerImage scene) {
        ComputePipeline extract = this.pipelines.get(Stage.EXTRACT);
        this.bindScene(extract.descriptors, frame, targets, scene);
        extract.descriptors.image(4, this.pyramid.levelView(0), 0);
        extract.dispatch(cb, frame, this.pyramid.width, this.pyramid.height);
        this.ctx.barriers.computeToCompute(cb);

        ComputePipeline downsample = this.pipelines.get(Stage.DOWNSAMPLE);
        for (int level = 1; level < this.pyramid.levels(); level++) {
            downsample.descriptors.image(0, this.pyramid.levelView(level - 1), this.sampler);
            downsample.descriptors.image(1, this.pyramid.levelView(level), 0);
            downsample.dispatch(cb, frame,
                    Math.max(this.pyramid.width >> level, 1), Math.max(this.pyramid.height >> level, 1));
            this.ctx.barriers.computeToCompute(cb);
        }

        ComputePipeline blur = this.pipelines.get(Stage.BLUR);
        blur.descriptors.image(0, this.pyramid.view, this.sampler);
        blur.descriptors.image(1, this.tiles.view, 0);
        blur.dispatch(cb, frame, this.tiles.width, this.tiles.height);
        this.ctx.barriers.computeToCompute(cb);
        this.ctx.profiler.mark(cb, Section.POST, "bloom");
    }

    private void writeSettings(int frame, SunflowerConfig config, boolean upscaled, int shownWidth,
                               int shownHeight) {
        float sharpening = config.taa && !upscaled ? SHARPENING_AFTER_TAA : SHARPENING;
        this.settings[frame].mapped()
                .putFloat(config.bloomStrength)
                .putFloat(config.saturation)
                .putFloat(config.sharpening ? sharpening : 0)
                .putInt(config.bloom ? 1 : 0)
                .putInt(config.bloom && config.bloomFog ? 1 : 0)
                .putInt(config.vignette ? 1 : 0)
                .putFloat((float) this.display.width / shownWidth)
                .putFloat((float) this.display.height / shownHeight)
                .putFloat(config.eyeAdaptation ? config.eyeAdaptationStrength : 0)
                .putFloat(this.eyeAdaptation.nextFrame(config.eyeAdaptation))
                .putFloat(config.hueKeeping)
                .putFloat(this.headroom);
    }

    /** The bindings of {@code post_settings.slang} and {@code post_scene.slang}. */
    private void bindScene(PassDescriptors descriptors, int frame, FrameTargets targets, SunflowerImage scene) {
        descriptors.buffer(0, this.settings[frame]);
        descriptors.image(1, scene.view, 0);
        descriptors.image(2, targets.image(Target.VIEW_Z).view, 0);
        descriptors.image(3, targets.image(Target.TRANSLUCENT_ADD).view, 0);
    }

    /** After the final post pass the hands can overwrite this at display coordinates, ignoring any overscan. */
    public SunflowerImage handLightScratch() {
        return this.graded;
    }

    public long imageBytes() {
        return this.images().mapToLong(image -> image.sizeBytes).sum();
    }

    private Stream<SunflowerImage> images() {
        return this.display == null
                ? Stream.empty()
                : Stream.of(this.pyramid, this.tiles, this.graded, this.antiAliased, this.display,
                        this.previousDisplay).filter(Objects::nonNull);
    }

    public void release() {
        this.images().forEach(SunflowerImage::close);
        this.display = null;
        this.previousDisplay = null;
        this.antiAliased = null;
        this.pyramid = null;
        this.tiles = null;
        this.graded = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
        this.pipelines.values().forEach(ComputePipeline::close);
        if (this.eyeAdaptation != null) {
            this.eyeAdaptation.close();
        }
        Arrays.stream(this.settings).forEach(SunflowerBuffer::close);
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
