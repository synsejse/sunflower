package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Lays the {@link WeatherColumns} over the scene, see {@code weather_pass.slang}. Has an image of its own for that, as
 * the next frame still needs the one without them.
 */
public final class WeatherPass implements AutoCloseable {
    /** {@code Picture} in {@code weather_pass.slang}. */
    private static final int PICTURE_BYTES = 4 * Integer.BYTES;

    private final SunflowerVulkanContext ctx;
    private final ComputePipeline pipeline;
    private final ImageSlot picture;

    /** @throws RuntimeException if the shader fails to load */
    public WeatherPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = ComputePipeline.withPushConstants(ctx, "air/weather_pass", scene.descriptors, PICTURE_BYTES,
                Binding.IMAGE, Binding.IMAGE, Binding.IMAGE, Binding.IMAGE, Binding.SAMPLED, Binding.BUFFER,
                Binding.OUTPUT);
        this.picture = new ImageSlot(ctx, "scene with weather", VK12.VK_FORMAT_R16G16B16A16_SFLOAT);
    }

    /** Readies the image, outside of the frame's command buffers, or frees it while nothing falls. */
    public void beginFrame(FrameView view, WeatherColumns columns) {
        if (!columns.isFalling() || !view.picture().isFinished()) {
            this.picture.release();
        } else if (view.photo() == null) {
            this.picture.fit(view.picture().width(), view.picture().height());
        } else {
            this.picture.fit(view.picture().tracedWidth(), view.picture().tracedHeight());
        }
    }

    /** Whether there is anything to {@link #record} in this frame. */
    public boolean isNeeded() {
        return !this.picture.isEmpty();
    }

    /**
     * The caller orders this against what writes {@code scene} and what reads {@link #picture}.
     *
     * @param scene linear light, at the size of the picture, or as traced for a photo
     */
    public void record(VkCommandBuffer cb, int frame, FrameView view, FrameTargets targets, SunflowerImage scene,
                       WeatherColumns columns) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        SunflowerImage picture = this.picture.get();
        descriptors.image(0, scene);
        descriptors.image(1, targets.image(Target.VIEW_Z));
        descriptors.image(2, targets.image(Target.TRANSLUCENT_ADD));
        descriptors.image(3, targets.image(Target.TRANSLUCENT_MUL));
        descriptors.image(4, targets.image(Target.LIGHT_FOG));
        descriptors.buffer(5, columns.buffer(frame));
        descriptors.image(6, picture);

        // Anti-aliasing has moved the scene back to the middle of the pixels. Only frames of a photo come without it.
        float offsetX = view.photo() == null ? 0 : view.jitter().x() / picture.width;
        float offsetY = view.photo() == null ? 0 : view.jitter().y() / picture.height;
        // Picture in weather_pass.slang.
        int[] constants =
                {picture.width, picture.height, Float.floatToIntBits(offsetX), Float.floatToIntBits(offsetY)};
        this.pipeline.dispatch(cb, frame, picture.width, picture.height, constants);
        this.ctx.profiler.mark(cb, Section.POST, "weather");
    }

    /** The scene's linear light with the weather in front of it. */
    public SunflowerImage picture() {
        return this.picture.get();
    }

    public long imageBytes() {
        return this.picture.sizeBytes();
    }

    /** Frees the image until the next {@link #beginFrame}. */
    public void release() {
        this.picture.release();
    }

    @Override
    public void close() {
        this.pipeline.close();
        this.release();
    }
}
