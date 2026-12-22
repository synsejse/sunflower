package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Spreads light over its surroundings: halves it level by level and adds the levels up again from the smallest one, see
 * {@code bloom_downsample_pass.slang} and {@code bloom_upsample_pass.slang}. The first level is half as large as the
 * picture. Whoever uses this fills it and finds the bloom there afterwards.
 */
public final class Bloom implements AutoCloseable {
    private static final int FORMAT = VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32;
    /** The smallest level has at least this many rows, so that light spreads as far on every display. */
    private static final int MIN_ROWS = 8;

    private final SunflowerVulkanContext ctx;
    private final ImageSlot levels;
    private final ComputePipeline downsample;
    private final ComputePipeline upsample;

    public Bloom(SunflowerVulkanContext ctx, SceneBindings scene, String name) {
        this.ctx = ctx;
        this.levels = new ImageSlot(ctx, name, FORMAT);
        this.downsample = new ComputePipeline(ctx, "post/bloom/bloom_downsample_pass", scene.descriptors,
                Binding.SAMPLED, Binding.OUTPUT);
        this.upsample = new ComputePipeline(ctx, "post/bloom/bloom_upsample_pass", scene.descriptors,
                Binding.SAMPLED, Binding.OUTPUT);
    }

    /** For a picture of this size. Not while commands are recorded, as new images need some of their own. */
    public void fit(int pictureWidth, int pictureHeight) {
        int width = Math.max(pictureWidth / 2, 1);
        int height = Math.max(pictureHeight / 2, 1);
        int levelCount = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(height / MIN_ROWS, 1));
        this.levels.fitLevels(width, height, levelCount);
    }

    /** The largest level has the light in it, then the bloom. */
    public SunflowerImage image() {
        return this.levels.get();
    }

    /** The caller has written the largest level and orders its commands before and after this. */
    public void record(VkCommandBuffer cb, int frame) {
        SunflowerImage image = this.levels.get();
        for (int level = 1; level < image.levels(); level++) {
            this.dispatch(cb, frame, this.downsample, image, level - 1, level);
        }
        for (int level = image.levels() - 2; level >= 0; level--) {
            this.dispatch(cb, frame, this.upsample, image, level + 1, level);
        }
    }

    private void dispatch(VkCommandBuffer cb, int frame, ComputePipeline pipeline, SunflowerImage image,
                          int source, int target) {
        this.ctx.barriers.computeToCompute(cb);
        pipeline.descriptors.image(0, image.levelView(source));
        pipeline.descriptors.image(1, image.levelView(target));
        pipeline.dispatch(cb, frame, Math.max(image.width >> target, 1), Math.max(image.height >> target, 1));
    }

    public long imageBytes() {
        return this.levels.sizeBytes();
    }

    public void release() {
        this.levels.release();
    }

    @Override
    public void close() {
        this.release();
        this.downsample.close();
        this.upsample.close();
    }
}
