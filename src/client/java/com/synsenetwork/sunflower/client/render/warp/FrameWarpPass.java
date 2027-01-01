package com.synsenetwork.sunflower.client.render.warp;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.gpu.memory.ImageSlot;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.gpu.pipeline.PassDescriptors;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Turns the exposed HDR picture with the camera. Fills what comes into view at the edges
 * from the previous picture or from what is next to it, see {@code frame_warp_pass.slang}. The traced pictures may be
 * larger than what it shows of them.
 */
public final class FrameWarpPass implements AutoCloseable {
    /** {@code Warp} in {@code frame_warp_pass.slang}. */
    private static final int SETTINGS_BYTES = 272;

    private final Gpu gpu;
    private final FrameBuffers settings;
    private final ComputePipeline pipeline;
    private final ImageSlot color;
    private final ImageSlot depth;
    private boolean closed;

    public FrameWarpPass(Gpu gpu, SceneBindings scene) {
        this.gpu = gpu;
        this.pipeline = new ComputePipeline(gpu, "post/frame_warp_pass", scene.descriptors,
                Binding.UNIFORMS,
                Binding.SAMPLED, Binding.IMAGE,
                Binding.SAMPLED, Binding.IMAGE,
                Binding.OUTPUT, Binding.OUTPUT);
        this.settings = new FrameBuffers(
                gpu, "frame warp settings", SETTINGS_BYTES, BufferUse.UNIFORMS);
        this.color = new ImageSlot(gpu, "turned picture", PixelFormat.RGBA16F);
        this.depth = new ImageSlot(gpu, "turned depth", PixelFormat.R32F);
    }

    /** To the size of the display. Outside of {@link #record}, as new images need their own commands. */
    public void resize(int width, int height) {
        this.color.fit(width, height);
        this.depth.fit(width, height);
    }

    /**
     * The caller has to order what it does with the returned picture after this.
     *
     * @param previous the last frame's picture as it was traced, {@code null} if that showed another world
     * @param turned   from the same eye as {@code traced}
     */
    public TracedPicture record(GpuCommands commands, TracedPicture traced, @Nullable TracedPicture previous,
                                CameraView turned) {
        // In doubles, so that a turn by nothing moves nothing.
        Matrix4d turnedToWorld = new Matrix4d(turned.worldToClip()).invert();
        Matrix4d turnedToTraced = new Matrix4d(traced.view().worldToClip()).mul(turnedToWorld);
        Matrix4d turnedToPrevious = new Matrix4d();
        if (previous != null) {
            Vec3 moved = turned.camera().subtract(previous.view().camera());
            turnedToPrevious.set(previous.view().worldToClip())
                    .translate(moved.x, moved.y, moved.z)
                    .mul(turnedToWorld);
        }

        SunflowerImage color = this.color.get();
        SunflowerImage depth = this.depth.get();
        Std140Writer out = new Std140Writer(this.settings.get().mapped());
        out.put(new Matrix4f(turnedToTraced)).put(new Matrix4f(turnedToTraced.invert()));
        out.put(new Matrix4f(turnedToPrevious)).put(new Matrix4f(turnedToPrevious.invert()));
        out.put(color.width, color.height).put(previous != null ? 1 : 0).alignToStruct();

        TracedPicture edges = previous != null ? previous : traced;
        PassDescriptors descriptors = this.pipeline.descriptors;
        descriptors.buffer(0, this.settings.get());
        descriptors.image(1, traced.color());
        descriptors.image(2, traced.depth());
        descriptors.image(3, edges.color());
        descriptors.image(4, edges.depth());
        descriptors.image(5, color);
        descriptors.image(6, depth);
        this.pipeline.dispatch(commands, color.width, color.height);
        commands.mark(Section.POST, "frame warp");
        return new TracedPicture(color, depth, turned);
    }

    public long imageBytes() {
        return this.color.sizeBytes() + this.depth.sizeBytes();
    }

    public void release() {
        this.color.release();
        this.depth.release();
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
        this.pipeline.close();
        this.settings.close();
    }
}
