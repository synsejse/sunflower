package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.fsr.FsrLibrary;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.lang.foreign.MemorySegment;

/**
 * Makes the scene's linear light at the size of the picture from a frame that was traced smaller, with AMD's FSR 4. Its
 * network knows from the frames before what lies between the traced pixels, as each frame's camera rays go through
 * other points of them ({@code FrameView.jitter}). That smooths edges too, so it takes the place of
 * {@code TemporalAntiAliasingPass}.
 *
 * <p>An experiment: only for devices that were created with {@code RayTracingFeatures.FSR_4}, and only with the library
 * of {@code FsrLibrary}. Takes no memory while it is off.
 */
public final class FsrUpscaler implements AutoCloseable {
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;

    private final SunflowerVulkanContext ctx;
    /** {@code null} if there is nothing to upscale with. */
    private final @Nullable FsrLibrary library;
    /** FSR's own state for one pair of sizes. {@code null} while off, together with the picture. */
    private @Nullable MemorySegment context;
    private @Nullable SunflowerImage picture;
    private int tracedWidth;
    private int tracedHeight;
    /** Whether the next frame has nothing to do with those before. */
    private boolean restarts;
    /** Whether FSR has turned the device down, or failed on it. */
    private boolean failed;
    private boolean closed;

    public FsrUpscaler(SunflowerVulkanContext ctx) {
        this.ctx = ctx;

        var capabilities = ctx.vkDevice().getCapabilities();
        if (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8) {
            Sunflower.LOGGER.info("No FSR 4 upscaling: the device lacks what its network needs");
            this.library = null;
            return;
        }

        FsrLibrary loaded = null;
        try {
            loaded = FsrLibrary.load();
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.info("No FSR 4 upscaling: {}", e.getMessage());
        }
        this.library = loaded;
    }

    /**
     * Readies FSR for a frame, or releases it. Has to come before the frame's command buffer.
     *
     * @return whether the frame is to be traced at {@link #tracedWidth} by {@link #tracedHeight} and handed to
     *         {@link #record}
     */
    public boolean beginFrame(@Nullable UpscalingMode mode, int pictureWidth, int pictureHeight) {
        if (this.library == null || this.failed || mode == null || mode == UpscalingMode.OFF) {
            this.release();
            return false;
        }

        // Rounded down, as FSR does itself.
        int width = Math.max((int) (pictureWidth / mode.ratio), 1);
        int height = Math.max((int) (pictureHeight / mode.ratio), 1);
        if (this.picture != null && this.picture.width == pictureWidth && this.picture.height == pictureHeight
                && this.tracedWidth == width && this.tracedHeight == height) {
            return true;
        }

        this.release();
        try {
            this.context = this.library.createContext(this.ctx.vkDevice(), width, height, pictureWidth, pictureHeight);
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.error("FSR 4 stays off", e);
            this.failed = true;
            return false;
        }

        this.picture = new SunflowerImage(this.ctx, "upscaled scene light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT,
                pictureWidth, pictureHeight, USAGE);
        this.tracedWidth = width;
        this.tracedHeight = height;
        this.restarts = true;
        Sunflower.LOGGER.info("FSR 4 upscales {}x{} to {}x{}", width, height, pictureWidth, pictureHeight);
        return true;
    }

    public int tracedWidth() {
        return this.tracedWidth;
    }

    public int tracedHeight() {
        return this.tracedHeight;
    }

    /** Keeps the next frame from being compared to the last one, which showed another world. */
    public void resetHistory() {
        this.restarts = true;
    }

    /**
     * FSR orders itself after what was recorded before. The caller has to order what it does with the picture after
     * this.
     *
     * @return the scene's linear light at the size of the picture
     */
    public SunflowerImage record(VkCommandBuffer cb, int frame, FrameTargets targets, FrameView view) {
        try {
            // FSR counts the jitter as what moves the picture, which is the other way from where the rays go.
            this.library.dispatch(this.context, cb, targets.color(frame), targets.image(Target.DEPTH),
                    targets.image(Target.MOTION_VECTORS), this.picture, -view.jitter().x(), -view.jitter().y(),
                    this.restarts);
        } catch (IllegalStateException e) {
            // This frame's picture is lost. The next one is traced in full again.
            Sunflower.LOGGER.error("FSR 4 stays off", e);
            this.failed = true;
        }

        this.restarts = false;
        this.ctx.profiler.mark(cb, "upscaling");
        return this.picture;
    }

    public long imageBytes() {
        return this.picture == null ? 0 : this.picture.sizeBytes;
    }

    private void release() {
        if (this.context == null) {
            return;
        }

        // FSR doesn't wait for the GPU itself.
        MemorySegment finished = this.context;
        this.ctx.queueForDestroy(() -> this.library.destroyContext(finished));
        this.picture.close();
        this.context = null;
        this.picture = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
    }
}
