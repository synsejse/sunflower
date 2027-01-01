package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.render.SceneBindings;

/** The exposure that follows the brightness of the picture. It stays on the GPU, which measures and uses it. */
final class EyeAdaptation implements AutoCloseable {
    private static final double NS_PER_SECOND = 1e9;
    /** For a frame that has none before it to go on from. */
    private static final float NO_PREVIOUS_FRAME = -1;

    private final ComputePipeline pipeline;
    private final SunflowerBuffer exposure;
    /** 0 if the last frame did without. */
    private long lastFrameNs;

    EyeAdaptation(Gpu gpu, SceneBindings scene) {
        this.pipeline = new ComputePipeline(gpu, "post/eye_adaptation_pass", scene.descriptors,
                Binding.UNIFORMS, Binding.IMAGE, Binding.BUFFER);
        this.exposure = SunflowerBuffer.deviceLocal(
                gpu, "eye adaptation", Float.BYTES, BufferUse.STORAGE);
    }

    /** What {@code post_expose_pass.slang} reads. Holds nothing unless {@link #record} has run this frame. */
    SunflowerBuffer exposure() {
        return this.exposure;
    }

    /** @return the seconds since the last frame that adapted, negative if it has to start over */
    float nextFrame(boolean isOn) {
        if (!isOn) {
            this.lastFrameNs = 0;
            return NO_PREVIOUS_FRAME;
        }

        long now = System.nanoTime();
        float secondsPassed = this.lastFrameNs == 0
                ? NO_PREVIOUS_FRAME
                : (float) ((now - this.lastFrameNs) / NS_PER_SECOND);
        this.lastFrameNs = now;
        return secondsPassed;
    }

    void record(GpuCommands commands, SunflowerBuffer settings, SunflowerImage scene) {
        this.pipeline.descriptors.buffer(0, settings);
        this.pipeline.descriptors.image(1, scene);
        this.pipeline.descriptors.buffer(2, this.exposure);
        this.pipeline.dispatch(commands, 1, 1);
    }

    @Override
    public void close() {
        this.pipeline.close();
        this.exposure.close();
    }
}
