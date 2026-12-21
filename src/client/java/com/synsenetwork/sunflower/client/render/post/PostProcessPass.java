package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.BUFFER;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.IMAGE;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.OUTPUT;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.SAMPLED;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.UNIFORMS;

/**
 * Exposes the scene, adds bloom and smooths edges. Owns the FP16 pictures that the frame warp can turn, and the
 * scratch image that FXAA, the hands and display mapping use in turn. None of these sizes depend on the display format.
 */
public final class PostProcessPass implements AutoCloseable {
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

    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int BLOOM_FORMAT = VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32;

    private final SunflowerVulkanContext ctx;
    private final BloomDownsample bloom;
    private final FrameBuffers settings;
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    /** Only {@code null} if it has failed to load. */
    private EyeAdaptation eyeAdaptation;
    /** The scene in half its size, in a quarter, and so on. Empty without bloom. */
    private final ImageSlot pyramid;
    private final ImageSlot tiles;
    private final ImageSlot scratch;
    private ImageSlot picture;
    /** While the warp is on, the picture from the frame before this one. */
    private ImageSlot previous;
    private boolean fxaa;
    private boolean closed;

    /** @throws RuntimeException if a shader fails to load, with everything created before it closed again */
    public PostProcessPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.bloom = new BloomDownsample(ctx, scene);
        this.settings = new FrameBuffers(
                ctx, "post-processing settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        this.pyramid = new ImageSlot(ctx, "bloom pyramid", BLOOM_FORMAT);
        this.tiles = new ImageSlot(ctx, "bloom tiles", BLOOM_FORMAT);
        this.scratch = new ImageSlot(ctx, "picture scratch", PICTURE_FORMAT);
        this.picture = new ImageSlot(ctx, "exposed picture 0", PICTURE_FORMAT);
        this.previous = new ImageSlot(ctx, "exposed picture 1", PICTURE_FORMAT);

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
     * Readies the images for a frame, outside of its commands.
     *
     * @param needsScratch whether something else than FXAA uses {@link #scratch}
     */
    public void beginFrame(PictureSettings settings, boolean needsScratch) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        int width = settings.width();
        int height = settings.height();
        // An upscaler has smoothed the edges, and debug views are shown texel by texel.
        this.fxaa = config.fxaa && settings.isFinished() && !settings.upscaled();

        if (settings.warps()) {
            ImageSlot written = this.picture;
            this.picture = this.previous;
            this.previous = written;
        } else {
            this.previous.release();
        }
        this.picture.fit(width, height);

        // What isn't needed still has a binding.
        if (this.fxaa || needsScratch) {
            this.scratch.fit(width, height);
        } else {
            this.scratch.fit(1, 1);
        }

        if (config.bloom) {
            this.pyramid.fitLevels(Math.max(width / 2, 1), Math.max(height / 2, 1),
                    new BloomPyramid(width, height).levels());
            this.tiles.fit((int) Math.ceil(Math.min(width, BloomPyramid.MAX_REFERENCE_WIDTH) * TILES_WIDTH),
                    (int) Math.ceil(Math.min(height, BloomPyramid.MAX_REFERENCE_HEIGHT) * TILES_HEIGHT));
        } else {
            this.pyramid.release();
            this.tiles.fit(1, 1);
        }
    }

    /** Where {@link #record} puts this frame's exposed picture. The warp can read it for one more frame. */
    public SunflowerImage picture() {
        return this.picture.get();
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
            this.eyeAdaptation.record(cb, frame, this.settings.get(frame), scene);
            this.ctx.barriers.computeToCompute(cb);
            this.ctx.profiler.mark(cb, Section.POST, "eye adaptation");
        }
        if (config.bloom) {
            this.recordBloom(cb, frame, targets, scene);
        }

        SunflowerImage picture = this.picture.get();
        ComputePipeline expose = this.pipelines.get(Stage.EXPOSE);
        this.bindScene(expose.descriptors, frame, targets, scene);
        expose.descriptors.image(4, this.tiles.get());
        expose.descriptors.image(5, this.fxaa ? this.scratch.get() : picture);
        expose.descriptors.buffer(6, this.eyeAdaptation.exposure());
        expose.dispatch(cb, frame, picture.width, picture.height);

        if (this.fxaa) {
            this.ctx.barriers.computeToCompute(cb);
            ComputePipeline fxaa = this.pipelines.get(Stage.FXAA);
            fxaa.descriptors.image(0, this.scratch.get());
            fxaa.descriptors.image(1, picture);
            fxaa.dispatch(cb, frame, picture.width, picture.height);
        }
        this.ctx.profiler.mark(cb, Section.POST, "exposure and FXAA");
    }

    /** Halves and blurs the light into the six tiles that the exposure pass adds to the picture. */
    private void recordBloom(VkCommandBuffer cb, int frame, FrameTargets targets, SunflowerImage scene) {
        SunflowerImage pyramid = this.pyramid.get();
        ComputePipeline extract = this.pipelines.get(Stage.EXTRACT);
        this.bindScene(extract.descriptors, frame, targets, scene);
        extract.descriptors.image(4, pyramid.levelView(0));
        extract.dispatch(cb, frame, pyramid.width, pyramid.height);
        this.ctx.barriers.computeToCompute(cb);

        this.bloom.record(cb, frame, pyramid);

        SunflowerImage tiles = this.tiles.get();
        ComputePipeline blur = this.pipelines.get(Stage.BLUR);
        blur.descriptors.image(0, pyramid);
        blur.descriptors.image(1, tiles);
        blur.dispatch(cb, frame, tiles.width, tiles.height);
        this.ctx.barriers.computeToCompute(cb);
        this.ctx.profiler.mark(cb, Section.POST, "bloom");
    }

    private void writeSettings(int frame, SunflowerConfig config, int shownWidth, int shownHeight) {
        this.settings.get(frame).mapped()
                .putFloat(config.bloomStrength)
                .putInt(config.bloom ? 1 : 0)
                .putInt(config.bloom && config.bloomFog ? 1 : 0)
                .putFloat(config.eyeAdaptation ? config.eyeAdaptationStrength : 0)
                .putFloat((float) this.picture.get().width / shownWidth)
                .putFloat((float) this.picture.get().height / shownHeight)
                .putFloat(this.eyeAdaptation.nextFrame(config.eyeAdaptation));
    }

    /** The bindings of {@code post_settings.slang} and {@code post_scene.slang}. */
    private void bindScene(PassDescriptors descriptors, int frame, FrameTargets targets, SunflowerImage scene) {
        descriptors.buffer(0, this.settings.get(frame));
        descriptors.image(1, scene);
        descriptors.image(2, targets.image(Target.VIEW_Z));
        descriptors.image(3, targets.image(Target.TRANSLUCENT_ADD));
    }

    /** After FXAA, the hands may use this until display mapping takes it for the rest of the frame. */
    public SunflowerImage scratch() {
        return this.scratch.get();
    }

    public long imageBytes() {
        return this.slots().stream().mapToLong(ImageSlot::sizeBytes).sum();
    }

    private List<ImageSlot> slots() {
        return List.of(this.pyramid, this.tiles, this.scratch, this.picture, this.previous);
    }

    public void release() {
        this.slots().forEach(ImageSlot::release);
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
        this.settings.close();
    }
}
