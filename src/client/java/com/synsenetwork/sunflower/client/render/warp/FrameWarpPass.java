package com.synsenetwork.sunflower.client.render.warp;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Turns the exposed HDR picture with the camera. Fills what comes into view at the edges
 * from the previous picture or from what is next to it, see {@code frame_warp_pass.slang}. The traced pictures may be
 * larger than what it shows of them.
 */
public final class FrameWarpPass implements AutoCloseable {
    /** {@code Warp} in {@code frame_warp_pass.slang}. */
    private static final int SETTINGS_BYTES = 272;

    private final SunflowerVulkanContext ctx;
    private final FrameBuffers settings;
    private final ComputePipeline pipeline;
    private final ImageSlot color;
    private final ImageSlot depth;
    private boolean closed;

    /** @throws RuntimeException if the shader fails to load, with nothing left behind */
    public FrameWarpPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = new ComputePipeline(ctx, "post/frame_warp_pass", scene.descriptors,
                Binding.UNIFORMS,
                Binding.SAMPLED, Binding.IMAGE,
                Binding.SAMPLED, Binding.IMAGE,
                Binding.OUTPUT, Binding.OUTPUT);
        this.settings = new FrameBuffers(
                ctx, "frame warp settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        this.color = new ImageSlot(ctx, "turned picture", VK12.VK_FORMAT_R16G16B16A16_SFLOAT);
        this.depth = new ImageSlot(ctx, "turned depth", VK12.VK_FORMAT_R32_SFLOAT);
    }

    /** To the size of the display. Outside of {@link #record}, as new images need their own commands. */
    public void resize(int width, int height) {
        this.color.fit(width, height);
        this.depth.fit(width, height);
    }

    /**
     * The caller has to order what it does with the returned picture after this.
     *
     * @param previous   the last frame's picture as it was traced, {@code null} if that showed another world
     * @param turned     from the same eye as {@code traced}
     * @param tintsEdges whether to show where the edges come from
     */
    public TracedPicture record(VkCommandBuffer cb, int frame, TracedPicture traced, @Nullable TracedPicture previous,
                                CameraView turned, boolean tintsEdges) {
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
        Std140Writer out = new Std140Writer(this.settings.get(frame).mapped());
        out.put(new Matrix4f(turnedToTraced)).put(new Matrix4f(turnedToTraced.invert()));
        out.put(new Matrix4f(turnedToPrevious)).put(new Matrix4f(turnedToPrevious.invert()));
        out.put(previous != null ? 1 : 0).put(tintsEdges ? 1 : 0).put(color.width, color.height);

        TracedPicture edges = previous != null ? previous : traced;
        PassDescriptors descriptors = this.pipeline.descriptors;
        descriptors.buffer(0, this.settings.get(frame));
        descriptors.image(1, traced.color());
        descriptors.image(2, traced.depth());
        descriptors.image(3, edges.color());
        descriptors.image(4, edges.depth());
        descriptors.image(5, color);
        descriptors.image(6, depth);
        this.pipeline.dispatch(cb, frame, color.width, color.height);
        this.ctx.profiler.mark(cb, Section.POST, "frame warp");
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
