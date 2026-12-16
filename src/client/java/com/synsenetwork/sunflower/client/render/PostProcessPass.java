package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.FrameTargets.Target;
import com.synsenetwork.sunflower.client.vk.ComputePipeline;
import com.synsenetwork.sunflower.client.vk.DescriptorSets;
import com.synsenetwork.sunflower.client.vk.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import com.synsenetwork.sunflower.client.vk.VkImageAlloc;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Turns the scene's linear light into the finished picture: adds bloom, maps it to the display, grades its colors,
 * sharpens it and darkens its corners. Owns every image from the scene's light on.
 */
final class PostProcessPass implements AutoCloseable {
    private static final Binding UNIFORMS = Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
    private static final Binding IMAGE = Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
    private static final Binding SAMPLED = Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
    private static final Binding OUTPUT = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);

    /** The shaders, in the order they run. */
    private enum Stage {
        /** Halves the scene into the pyramid's first level, with the bloom fog in it. */
        EXTRACT("bloom_extract", UNIFORMS, IMAGE, IMAGE, IMAGE, OUTPUT),
        /** Halves one level of the pyramid into the next. */
        DOWNSAMPLE("bloom_downsample", SAMPLED, OUTPUT),
        /** Blurs six levels of the pyramid, side by side into one image. */
        BLUR("bloom_blur", SAMPLED, OUTPUT),
        /** Mixes these into the scene and maps it to the display. */
        GRADE("post_grade", UNIFORMS, IMAGE, IMAGE, IMAGE, SAMPLED, OUTPUT),
        /** Sharpens, darkens the corners and dithers. */
        FINAL("post_final", UNIFORMS, SAMPLED, OUTPUT);

        private final String file;
        private final Binding[] bindings;

        Stage(String file, Binding... bindings) {
            this.file = file;
            this.bindings = bindings;
        }
    }

    /** {@code PostSettings} in {@code post_settings.slang}. */
    private static final int SETTINGS_BYTES = 32;

    // Mirrored in bloom_tiles.slang: the screen size that larger ones count as, the part of it that all tiles together
    // take up, and how often the smallest tile halves the screen.
    private static final int MAX_REFERENCE_WIDTH = 1920;
    private static final int MAX_REFERENCE_HEIGHT = 1080;
    private static final double TILES_WIDTH = 0.255;
    private static final double TILES_HEIGHT = 0.39;
    private static final int LAST_TILE_LOD = 7;

    /** Complementary's default of 5, halved as it does without temporal anti-aliasing. */
    private static final float SHARPENING = 2.5f;

    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
    private static final int LIGHT_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;

    private final VkContext ctx;
    private final long sampler;
    private final VkBufferAlloc[] settings = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    /** For each level of the pyramid but the first. */
    private final List<DescriptorSets> downsampleDescriptors = new ArrayList<>();
    /** The scene in half its size, in a quarter, and so on. All images are {@code null} until the first resize. */
    private VkImageAlloc pyramid;
    private VkImageAlloc tiles;
    private VkImageAlloc graded;
    private VkImageAlloc display;
    /** The two take turns, so that the last frame's picture outlives the next one. */
    private VkImageAlloc previousDisplay;
    private boolean closed;

    /** @throws RuntimeException if a shader fails to load, with everything created before it closed again */
    PostProcessPass(VkContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.sampler = ctx.createLinearSampler("post-processing");

        for (int i = 0; i < this.settings.length; i++) {
            this.settings[i] = VkBufferAlloc.hostVisible(
                    ctx, "post-processing settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }

        try {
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
    boolean beginFrame(int width, int height) {
        if (this.display != null && this.display.width == width && this.display.height == height) {
            VkImageAlloc finished = this.display;
            this.display = this.previousDisplay;
            this.previousDisplay = finished;
            return false;
        }

        this.closeImages();

        int halfWidth = Math.max(width / 2, 1);
        int halfHeight = Math.max(height / 2, 1);
        double enlargement = Math.max(1,
                Math.max((double) width / MAX_REFERENCE_WIDTH, (double) height / MAX_REFERENCE_HEIGHT));
        // The first level has already halved the screen once, so the last one's index is one less than its LOD.
        int neededLevels = LAST_TILE_LOD + (int) Math.ceil(Math.log(enlargement) / Math.log(2));
        int possibleLevels = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(halfWidth, halfHeight));
        this.pyramid = new VkImageAlloc(this.ctx, "bloom pyramid", LIGHT_FORMAT, halfWidth, halfHeight, USAGE,
                Math.min(neededLevels, possibleLevels));
        for (int level = 1; level < this.pyramid.levels(); level++) {
            this.downsampleDescriptors.add(this.pipelines.get(Stage.DOWNSAMPLE).createDescriptors());
        }

        this.tiles = new VkImageAlloc(this.ctx, "bloom tiles", LIGHT_FORMAT,
                (int) Math.ceil(Math.min(width, MAX_REFERENCE_WIDTH) * TILES_WIDTH),
                (int) Math.ceil(Math.min(height, MAX_REFERENCE_HEIGHT) * TILES_HEIGHT), USAGE);
        this.graded = new VkImageAlloc(this.ctx, "graded picture", LIGHT_FORMAT, width, height, USAGE);
        this.display = this.createDisplay(0, width, height);
        this.previousDisplay = this.createDisplay(1, width, height);
        return true;
    }

    private VkImageAlloc createDisplay(int index, int width, int height) {
        return new VkImageAlloc(this.ctx, "finished picture " + index, VK12.VK_FORMAT_R8G8B8A8_UNORM, width, height,
                USAGE | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
    }

    /** Where {@link #record} puts this frame's finished picture. It stays there for the next frame, too. */
    VkImageAlloc display() {
        return this.display;
    }

    /**
     * The caller has to order what it does with the finished picture after this.
     *
     * @param shownWidth  how much of the middle the display shows, in pixels. It gets the dark corners.
     * @param shownHeight the same upwards
     */
    void record(VkCommandBuffer cb, int frame, FrameTargets targets, int shownWidth, int shownHeight) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.writeSettings(frame, config, shownWidth, shownHeight);
        if (config.bloom) {
            this.recordBloom(cb, frame, targets);
        }

        ComputePipeline grade = this.pipelines.get(Stage.GRADE);
        this.bindScene(grade.descriptors, frame, targets);
        grade.descriptors.image(frame, 4, this.tiles.view, this.sampler);
        grade.descriptors.image(frame, 5, this.graded.view, 0);
        grade.dispatch(cb, frame, this.graded.width, this.graded.height);
        this.ctx.computeBarrier(cb);

        ComputePipeline last = this.pipelines.get(Stage.FINAL);
        last.descriptors.buffer(frame, 0, this.settings[frame]);
        last.descriptors.image(frame, 1, this.graded.view, this.sampler);
        last.descriptors.image(frame, 2, this.display.view, 0);
        last.dispatch(cb, frame, this.display.width, this.display.height);
        this.ctx.profiler.mark(cb, "color grading");
    }

    private void recordBloom(VkCommandBuffer cb, int frame, FrameTargets targets) {
        ComputePipeline extract = this.pipelines.get(Stage.EXTRACT);
        this.bindScene(extract.descriptors, frame, targets);
        extract.descriptors.image(frame, 4, this.pyramid.levelView(0), 0);
        extract.dispatch(cb, frame, this.pyramid.width, this.pyramid.height);
        this.ctx.computeBarrier(cb);

        ComputePipeline downsample = this.pipelines.get(Stage.DOWNSAMPLE);
        for (int level = 1; level < this.pyramid.levels(); level++) {
            DescriptorSets descriptors = this.downsampleDescriptors.get(level - 1);
            descriptors.image(frame, 0, this.pyramid.levelView(level - 1), this.sampler);
            descriptors.image(frame, 1, this.pyramid.levelView(level), 0);
            downsample.dispatch(cb, frame, descriptors,
                    Math.max(this.pyramid.width >> level, 1), Math.max(this.pyramid.height >> level, 1));
            this.ctx.computeBarrier(cb);
        }

        ComputePipeline blur = this.pipelines.get(Stage.BLUR);
        blur.descriptors.image(frame, 0, this.pyramid.view, this.sampler);
        blur.descriptors.image(frame, 1, this.tiles.view, 0);
        blur.dispatch(cb, frame, this.tiles.width, this.tiles.height);
        this.ctx.computeBarrier(cb);
        this.ctx.profiler.mark(cb, "bloom");
    }

    private void writeSettings(int frame, SunflowerConfig config, int shownWidth, int shownHeight) {
        this.settings[frame].mapped()
                .putFloat(config.bloomStrength)
                .putFloat(config.saturation)
                .putFloat(config.sharpening ? SHARPENING : 0)
                .putInt(config.bloom ? 1 : 0)
                .putInt(config.bloom && config.bloomFog ? 1 : 0)
                .putInt(config.vignette ? 1 : 0)
                .putFloat((float) this.display.width / shownWidth)
                .putFloat((float) this.display.height / shownHeight);
    }

    /** The bindings of {@code post_settings.slang} and {@code post_scene.slang}. */
    private void bindScene(DescriptorSets descriptors, int frame, FrameTargets targets) {
        descriptors.buffer(frame, 0, this.settings[frame]);
        descriptors.image(frame, 1, targets.color(frame).view, 0);
        descriptors.image(frame, 2, targets.image(Target.VIEW_Z).view, 0);
        descriptors.image(frame, 3, targets.image(Target.TRANSLUCENT_ADD).view, 0);
    }

    long imageBytes() {
        return this.images().mapToLong(image -> image.sizeBytes).sum();
    }

    private Stream<VkImageAlloc> images() {
        return this.display == null
                ? Stream.empty()
                : Stream.of(this.pyramid, this.tiles, this.graded, this.display, this.previousDisplay);
    }

    private void closeImages() {
        this.images().forEach(VkImageAlloc::close);
        this.downsampleDescriptors.forEach(DescriptorSets::close);
        this.downsampleDescriptors.clear();
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.closeImages();
        this.pipelines.values().forEach(ComputePipeline::close);
        Arrays.stream(this.settings).forEach(VkBufferAlloc::close);
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
