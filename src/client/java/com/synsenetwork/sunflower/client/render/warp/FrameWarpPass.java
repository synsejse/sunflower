package com.synsenetwork.sunflower.client.render.warp;

import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Arrays;

/**
 * Shows a finished picture as a camera that has turned since would see it, and fills what comes into view at the edges
 * from the previous picture or from what is next to it, see {@code frame_warp_pass.slang}. The traced pictures may be
 * larger than what it shows of them.
 */
public final class FrameWarpPass implements AutoCloseable {
    /** {@code Warp} in {@code frame_warp_pass.slang}. */
    private static final int SETTINGS_BYTES = 288;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;

    private final SunflowerVulkanContext ctx;
    private final long sampler;
    private final SunflowerBuffer[] settings = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private final ComputePipeline pipeline;
    /** Both are {@code null} until a picture is turned for the first time. */
    private @Nullable SunflowerImage color;
    private @Nullable SunflowerImage depth;
    private boolean closed;

    /** @throws RuntimeException if the shader fails to load, with nothing left behind */
    public FrameWarpPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.pipeline = new ComputePipeline(ctx, "post/frame_warp_pass", scene.descriptors,
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
                Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE));
        this.sampler = ctx.createLinearSampler("frame warp");
        for (int i = 0; i < this.settings.length; i++) {
            this.settings[i] = SunflowerBuffer.hostVisible(
                    ctx, "frame warp settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    /**
     * To the size of the display. Outside of {@link #record}, as new images need commands of their own.
     *
     * @param format that of the traced pictures: {@code R8G8B8A8_UNORM}, or {@code R16G16B16A16_SFLOAT} for HDR
     */
    public void resize(int width, int height, int format) {
        if (this.color != null && this.color.width == width && this.color.height == height
                && this.color.format == format) {
            return;
        }

        this.release();
        this.color = new SunflowerImage(this.ctx, "turned picture", format, width, height,
                USAGE | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        this.depth = new SunflowerImage(this.ctx, "turned depth", VK12.VK_FORMAT_R32_SFLOAT, width, height, USAGE);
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
            var moved = turned.camera().subtract(previous.view().camera());
            turnedToPrevious.set(previous.view().worldToClip())
                    .translate(moved.x, moved.y, moved.z)
                    .mul(turnedToWorld);
        }

        var out = new Std140Writer(this.settings[frame].mapped());
        out.put(new Matrix4f(turnedToTraced)).put(new Matrix4f(turnedToTraced.invert()));
        out.put(new Matrix4f(turnedToPrevious)).put(new Matrix4f(turnedToPrevious.invert()));
        out.put(previous != null ? 1 : 0).put(tintsEdges ? 1 : 0)
                .put(this.color.width, this.color.height)
                .put(this.color.format == VK12.VK_FORMAT_R16G16B16A16_SFLOAT ? 1 : 0);

        TracedPicture edges = previous != null ? previous : traced;
        var descriptors = this.pipeline.descriptors;
        descriptors.buffer(0, this.settings[frame]);
        descriptors.image(1, traced.color().view, this.sampler);
        descriptors.image(2, traced.depth().view, 0);
        descriptors.image(3, edges.color().view, this.sampler);
        descriptors.image(4, edges.depth().view, 0);
        descriptors.image(5, this.color.view, 0);
        descriptors.image(6, this.depth.view, 0);
        this.pipeline.dispatch(cb, frame, this.color.width, this.color.height);
        this.ctx.profiler.mark(cb, Section.POST, "frame warp");
        return new TracedPicture(this.color, this.depth, turned);
    }

    public long imageBytes() {
        return this.color == null ? 0 : this.color.sizeBytes + this.depth.sizeBytes;
    }

    public void release() {
        if (this.color != null) {
            this.color.close();
            this.depth.close();
            this.color = null;
            this.depth = null;
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
        this.pipeline.close();
        Arrays.stream(this.settings).forEach(SunflowerBuffer::close);
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
