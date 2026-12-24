package com.synsenetwork.sunflower.client.render.photo;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.PictureSettings;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.joml.Vector2f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Averages the scene's linear light over all frames since anything in the picture has last changed, see
 * {@code photo_exposure_pass.slang}. Starts with the last picture from before that, goes on with frames that are
 * denoised as in the game, so that a change of the lens shows at once, and then with what the rays really find. The
 * picture gets as exact as a path tracer can make it, the longer everything stays as it is.
 */
public final class LongExposure implements AutoCloseable {
    /**
     * What has to stay the same for frames to add up.
     *
     * @param view          where the frame is traced from, without a lens
     * @param sceneRevision changes with everything that a frozen world still loads
     * @param photoScale    {@link PhotoSettings#photoScale}
     */
    public record Scene(CameraView view, PictureSettings picture, long sceneRevision, boolean showsPlayer,
                        PhotoSky sky, int photoScale) {
    }

    private static final int FORMAT = VK12.VK_FORMAT_R32G32B32A32_SFLOAT;
    /** {@code Share} in {@code photo_exposure_pass.slang}. */
    private static final int SHARE_BYTES = 3 * Integer.BYTES;

    /** How many frames are denoised, each with a weight of 1. */
    private static final int SMOOTH_FRAMES = 120;
    /** Of the picture from before, which has averaged the frames of a few moments already. */
    private static final float LAST_PICTURE_WEIGHT = 15;
    /**
     * How much more all frames before may weigh with every denoised one. Of the picture from before, which another lens
     * may have taken, hardly anything is left that way after the last of those.
     */
    private static final float KEPT_WEIGHT_PER_FRAME = 0.5F;
    /**
     * After as many raw frames, one weighs as much as one that is denoised. They count for more and more, so that the
     * noise of the first ones hardly shows, and what is not quite right in the denoised ones still fades away.
     */
    private static final float RAW_FRAMES_TO_FULL_WEIGHT = 1000;

    /**
     * The steps of the R4 sequence, whose points fill four dimensions evenly however many there are: powers of the
     * number that solves x⁵ = x + 1.
     */
    private static final double[] SEQUENCE_STEPS =
            {0.856674883854503, 0.733891856627126, 0.628706721040352, 0.538597257226137};

    private final SunflowerVulkanContext ctx;
    private final ComputePipeline pipeline;
    private final ImageSlot average;
    /** The same for photos of more pixels than the window has. Without an image unless that is set. */
    private final ImageSlot largeAverage;
    /** {@code null} while frames don't add up. */
    private @Nullable Scene scene;
    private PhotoLens lens;
    /** Since the scene or the lens has changed. */
    private int frames;
    /** Goes on through changes, which start anywhere in the sequence just as well. */
    private int sequenceIndex;

    /** @throws RuntimeException if the shader fails to load */
    public LongExposure(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = ComputePipeline.withPushConstants(ctx, "post/photo_exposure_pass", scene.descriptors,
                SHARE_BYTES, Binding.IMAGE, Binding.OUTPUT);
        this.average = new ImageSlot(ctx, "long exposure", FORMAT);
        this.largeAverage = new ImageSlot(ctx, "long exposure of the photo", FORMAT);
    }

    /**
     * Decides what the next frame is.
     *
     * @param scene      {@code null} if it can't stay the same, as while the world goes on
     * @param takesPhoto {@link PhotoSample#takesPhoto}
     * @return {@code null} for a frame as in the game, which shows something new and starts over
     */
    public @Nullable PhotoSample beginFrame(@Nullable Scene scene, PhotoLens lens, boolean takesPhoto) {
        boolean isSameScene = scene != null && scene.equals(this.scene);
        boolean isSameLens = this.lens != null && lens.matches(this.lens);
        this.scene = scene;
        this.lens = lens;
        if (!isSameScene) {
            this.frames = 0;
            return null;
        }

        if (!isSameLens) {
            this.frames = 0;
        }
        this.frames++;
        this.sequenceIndex++;
        int rawFrames = this.rawFrames();
        Vector2f jitter = new Vector2f(this.sequence(0) - 0.5F, this.sequence(1) - 0.5F);
        Vector2f lensPoint = this.onDisc(this.sequence(2), this.sequence(3));
        boolean isRaw = rawFrames > 0;
        float weight = isRaw ? rawFrames / RAW_FRAMES_TO_FULL_WEIGHT : 1;
        float keptWeight = isRaw
                ? Float.MAX_VALUE
                : Math.max(LAST_PICTURE_WEIGHT, this.frames * KEPT_WEIGHT_PER_FRAME);
        return new PhotoSample(jitter, lensPoint, isRaw, weight, keptWeight, scene.photoScale(), takesPhoto);
    }

    /** How many frames of what the rays really find are in the picture. */
    public int rawFrames() {
        return Math.max(this.frames - SMOOTH_FRAMES, 0);
    }

    /** Outside of the frame's command buffers, as a new image needs commands of its own. */
    public void resize(int width, int height, int photoScale) {
        this.average.fit(width, height);
        if (photoScale > 1) {
            this.largeAverage.fit(width * photoScale, height * photoScale);
        } else {
            this.largeAverage.release();
        }
    }

    /**
     * The caller orders this against what writes {@code light} and what reads the pictures.
     *
     * @param light  the scene's linear light, at the size of the window without a {@code sample}, or else as traced
     * @param sample what {@link #beginFrame} has returned
     */
    public void record(VkCommandBuffer cb, int frame, SunflowerImage light, @Nullable PhotoSample sample) {
        // Share in photo_exposure_pass.slang.
        int[] share = sample == null
                ? new int[]{1, Float.floatToIntBits(LAST_PICTURE_WEIGHT), 0}
                : new int[]{0, Float.floatToIntBits(sample.weight()), Float.floatToIntBits(sample.keptWeight())};
        this.add(cb, frame, light, this.average.get(), share);
        if (this.largeAverage.get() != null) {
            this.add(cb, frame, light, this.largeAverage.get(), share);
        }
        this.ctx.profiler.mark(cb, Section.POST, "long exposure");
    }

    private void add(VkCommandBuffer cb, int frame, SunflowerImage light, SunflowerImage average, int[] share) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        descriptors.image(0, light);
        descriptors.image(1, average);
        this.pipeline.dispatch(cb, frame, average.width, average.height, share);
    }

    /**
     * The scene's linear light.
     *
     * @param scale {@code FrameView.pictureScale} of the frame
     */
    public SunflowerImage picture(int scale) {
        return scale > 1 ? this.largeAverage.get() : this.average.get();
    }

    public long imageBytes() {
        return this.average.sizeBytes() + this.largeAverage.sizeBytes();
    }

    /** Forgets the pictures and frees their images. */
    public void release() {
        this.scene = null;
        this.frames = 0;
        this.average.release();
        this.largeAverage.release();
    }

    /** From 0 to 1. */
    private float sequence(int dimension) {
        double position = 0.5 + SEQUENCE_STEPS[dimension] * this.sequenceIndex;
        return (float) (position - Math.floor(position));
    }

    /** Spreads evenly over the disc what is spread evenly over the unit square. */
    private Vector2f onDisc(float x, float y) {
        double radius = Math.sqrt(x);
        double angle = 2 * Math.PI * y;
        return new Vector2f((float) (radius * Math.cos(angle)), (float) (radius * Math.sin(angle)));
    }

    @Override
    public void close() {
        this.release();
        this.pipeline.close();
    }
}
