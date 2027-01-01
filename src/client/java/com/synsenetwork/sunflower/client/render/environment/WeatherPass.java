package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.ImageSlot;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.gpu.pipeline.PassDescriptors;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;

/**
 * Lays the {@link WeatherColumns} over the scene, see {@code weather_pass.slang}. Has an image of its own for that, as
 * the next frame still needs the one without them.
 */
public final class WeatherPass implements AutoCloseable {
    /** {@code Picture} in {@code weather_pass.slang}. */
    private static final int PICTURE_BYTES = 4 * Integer.BYTES;

    private final Gpu gpu;
    private final ComputePipeline pipeline;
    private final ImageSlot picture;

    /** @throws RuntimeException if the shader fails to load */
    public WeatherPass(Gpu gpu, SceneBindings scene) {
        this.gpu = gpu;
        this.pipeline = ComputePipeline.withPushConstants(gpu, "air/weather_pass", scene.descriptors, PICTURE_BYTES,
                Binding.IMAGE, Binding.IMAGE, Binding.IMAGE, Binding.IMAGE, Binding.SAMPLED, Binding.BUFFER,
                Binding.OUTPUT);
        this.picture = new ImageSlot(gpu, "scene with weather", PixelFormat.RGBA16F);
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
    public void record(GpuCommands commands, FrameView view, FrameTargets targets, SunflowerImage scene,
                       WeatherColumns columns) {
        PassDescriptors descriptors = this.pipeline.descriptors;
        SunflowerImage picture = this.picture.get();
        descriptors.image(0, scene);
        descriptors.image(1, targets.image(Target.VIEW_Z));
        descriptors.image(2, targets.image(Target.TRANSLUCENT_ADD));
        descriptors.image(3, targets.image(Target.TRANSLUCENT_MUL));
        descriptors.image(4, targets.image(Target.LIGHT_FOG));
        descriptors.buffer(5, columns.buffer());
        descriptors.image(6, picture);

        // Anti-aliasing has moved the scene back to the middle of the pixels. Only frames of a photo come without it.
        float offsetX = view.photo() == null ? 0 : view.jitter().x() / picture.width;
        float offsetY = view.photo() == null ? 0 : view.jitter().y() / picture.height;
        // Picture in weather_pass.slang.
        int[] constants =
                {picture.width, picture.height, Float.floatToIntBits(offsetX), Float.floatToIntBits(offsetY)};
        this.pipeline.dispatch(commands, picture.width, picture.height, constants);
        commands.mark(Section.POST, "weather");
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
