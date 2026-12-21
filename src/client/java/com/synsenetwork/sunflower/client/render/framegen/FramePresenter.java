package com.synsenetwork.sunflower.client.render.framegen;

import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.hdr.HdrOutput;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import it.unimi.dsi.fastutil.longs.LongList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.GameRenderState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.concurrent.locks.LockSupport;

/**
 * Puts a generated picture on screen before each traced frame. Vanilla owns the swapchain and shows one image of it
 * per frame, so {@code VulkanGpuSurfaceMixin} calls in here where it acquires, fills and presents that image: a second
 * image gets the picture of {@link FrameGenerator} in the same submission, and {@link FramePacer} presents both.
 *
 * <p>Up to two frames have images on their way, on top of the one that vanilla acquires for the next. A swapchain is
 * only bound to hand out as many images at a time as it has more than the surface's minimum, so it is made with more
 * while the setting is on.
 *
 * <p>Render thread only, except for {@link #exclusively}.
 */
public final class FramePresenter implements AutoCloseable {
    /** Two images each for two frames and one for the next, less the one that every swapchain can hand out. */
    private static final int SPARE_IMAGES = 4;
    private static final long ACQUIRE_RETRY_NS = 50_000;

    /**
     * For F3.
     *
     * @param enabled        whether the setting is on and the device can do it
     * @param shownPerSecond presents per second, generated ones included
     * @param offPaceMs      mean absolute distance from the midpoint of adjacent generated presents
     * @param peakMs         largest midpoint error in the last complete second
     * @param lateFrames     traced presents over 1 ms past their scheduled time in that second
     */
    public record Stats(boolean enabled, double shownPerSecond, double offPaceMs, double peakMs, int lateFrames) {
    }

    /** The generated picture of the frame that vanilla is about to present. */
    private record Between(int imageIndex, long presentSemaphore, long finishedCount) {
    }

    private final SunflowerVulkanContext ctx;
    private final FrameGenerator generator;
    private final HdrOutput hdr;
    private final FramePacer pacer;
    /** A timeline semaphore that counts the generated pictures the GPU has finished. */
    private final long finished;
    /**
     * What the second image of a frame is acquired with, in turns. Vanilla waits for the frame before the last one
     * before it starts a new one, so that one's semaphore is free again.
     */
    private final long[] acquireSemaphores = new long[2];
    private long finishedCount;
    private int acquireTurn;
    /** Whether the swapchain has {@link #SPARE_IMAGES} more than the surface's minimum. */
    private boolean hasSpareImages;
    /** Whether the surface can't have as many images as this takes. */
    private @Nullable String spareImageFailure;
    private @Nullable String skippedFrame;
    private @Nullable Between pending;
    private boolean closed;

    /** @param hdr what makes the finished frame for an HDR display, which is then shown in place of vanilla's */
    public FramePresenter(SunflowerVulkanContext ctx, FrameGenerator generator, HdrOutput hdr) {
        this.ctx = ctx;
        this.generator = generator;
        this.hdr = hdr;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pSemaphore = stack.mallocLong(1);
            VkSemaphoreTypeCreateInfo timeline = VkSemaphoreTypeCreateInfo.calloc(stack).sType$Default()
                    .semaphoreType(VK12.VK_SEMAPHORE_TYPE_TIMELINE);
            ctx.check(VK12.vkCreateSemaphore(ctx.vkDevice(),
                    VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(timeline), null, pSemaphore),
                    "Failed to create frame generation semaphore");
            this.finished = pSemaphore.get(0);

            for (int i = 0; i < this.acquireSemaphores.length; i++) {
                ctx.check(VK12.vkCreateSemaphore(ctx.vkDevice(), VkSemaphoreCreateInfo.calloc(stack).sType$Default(),
                        null, pSemaphore), "Failed to create frame generation semaphore");
                this.acquireSemaphores[i] = pSemaphore.get(0);
            }
        }
        ctx.label(VK12.VK_OBJECT_TYPE_SEMAPHORE, this.finished, "Sunflower generated frames");

        this.pacer = new FramePacer(ctx, this.finished);
    }

    private boolean isWanted() {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        return !this.closed && config.enabled && config.frameGeneration
                && this.generator.isAvailable(config.frameGenerator);
    }

    /** Whether the frames that are traced from now on get a generated picture before them. */
    public boolean isActive() {
        return this.isWanted() && this.hasSpareImages;
    }

    /** Why the swapchain shows no generated frames, or {@code null} if it does or could. */
    public @Nullable String presentationIssue() {
        if (this.spareImageFailure != null) {
            return this.spareImageFailure;
        }
        return this.hasSpareImages ? this.skippedFrame : "waiting for swapchain recreation";
    }

    /** Runs something that uses vanilla's queue or swapchain. Safe to call from any thread. */
    public void exclusively(Runnable work) {
        this.pacer.exclusively(() -> {
            work.run();
            return 0;
        });
    }

    /**
     * For a new swapchain.
     *
     * @param vanillaCount   how many images vanilla asks for
     * @param surfaceMaximum 0 if the surface has none
     * @return how many to ask for instead
     */
    public int imageCount(int vanillaCount, int surfaceMinimum, int surfaceMaximum) {
        this.hasSpareImages = false;
        this.spareImageFailure = null;
        this.skippedFrame = null;
        if (!this.isWanted()) {
            return vanillaCount;
        }

        int count = Math.max(vanillaCount, surfaceMinimum + SPARE_IMAGES);
        if (surfaceMaximum != 0 && count > surfaceMaximum) {
            Sunflower.LOGGER.warn("No frame generation: it takes {} swapchain images, and the surface has {} at most",
                    count, surfaceMaximum);
            this.spareImageFailure = "needs " + count + " swapchain images, surface allows " + surfaceMaximum;
            return vanillaCount;
        }

        this.hasSpareImages = true;
        return count;
    }

    /** Whether the swapchain was made for another state of the setting, with too few images or more than needed. */
    public boolean wantsOtherSwapchain() {
        return this.isWanted() ? !this.hasSpareImages && this.spareImageFailure == null : this.hasSpareImages;
    }

    /**
     * {@code vkAcquireNextImageKHR} for vanilla and for us. While the pacer still has pictures to show, it neither
     * waits for an image with the lock held, as the pacer frees them, nor without the lock.
     */
    public int acquire(VkDevice device, long swapchain, long timeoutNs, long semaphore, long fence,
                       IntBuffer pImageIndex) {
        if (this.pacer.isIdle()) {
            return KHRSwapchain.vkAcquireNextImageKHR(device, swapchain, timeoutNs, semaphore, fence,
                    pImageIndex);
        }

        long startNs = System.nanoTime();
        while (true) {
            int result = this.pacer.exclusively(() -> KHRSwapchain.vkAcquireNextImageKHR(
                    device, swapchain, 0, semaphore, fence, pImageIndex));
            if (result != VK12.VK_NOT_READY || timeoutNs == 0) {
                return result;
            }
            if (Long.compareUnsigned(System.nanoTime() - startNs, timeoutNs) >= 0) {
                return VK12.VK_TIMEOUT;
            }
            LockSupport.parkNanos(ACQUIRE_RETRY_NS);
        }
    }

    /**
     * Before vanilla blits its main target to the swapchain image of this frame, outside of any render pass: generates
     * the picture before it and blits that to another image, if the frame has one coming.
     *
     * @param swapchainImages   all of them
     * @param presentSemaphores vanilla's, one per image
     * @param mainColorImage    what vanilla is about to blit, {@code mainWidth} by {@code mainHeight}
     */
    public void showBetween(VulkanCommandEncoder encoder, long swapchain, LongList swapchainImages,
                            long[] presentSemaphores, int swapchainWidth, int swapchainHeight, long mainColorImage,
                            long mainColorView, int mainWidth, int mainHeight) {
        this.pending = null;
        this.skippedFrame = null;
        if (this.closed || !this.generator.isReady(mainWidth, mainHeight)) {
            return;
        }
        if (!this.hasSpareImages) {
            this.generator.skipFrame();
            return;
        }

        // The frame before the last one gives its images back, which this one takes.
        this.pacer.awaitAtMost(1);
        long acquireSemaphore = this.acquireSemaphores[this.acquireTurn];
        int imageIndex;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pImageIndex = stack.mallocInt(1);
            int result = this.acquire(this.ctx.vkDevice(), swapchain, FramePacer.TIMEOUT_NS, acquireSemaphore,
                    VK12.VK_NULL_HANDLE, pImageIndex);
            // Whatever is wrong with the swapchain, vanilla finds out when it acquires or presents.
            if (result != VK12.VK_SUCCESS && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                this.skippedFrame = "swapchain image acquisition returned " + result;
                this.generator.skipFrame();
                return;
            }
            imageIndex = pImageIndex.get(0);
        }
        this.acquireTurn = (this.acquireTurn + 1) % this.acquireSemaphores.length;

        VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();
        // Vanilla has just drawn its HUD. An HDR display gets another image than the main target, which the vendor
        // has to read then, and which vanilla's blit shows next without writing it again.
        long finishedImage = mainColorImage;
        if (this.hdr.display.isHdr()) {
            finishedImage = this.hdr.presentForGeneration(cb, mainColorImage, mainColorView);
            this.ctx.barriers.aroundVendorCommands(cb);
        } else {
            this.ctx.barriers.full(cb);
        }
        this.ctx.profiler.mark(cb, Section.GAPS, "HUD and display encoding");
        SunflowerImage between = this.generator.record(cb, finishedImage);
        // Vanilla reads its main target again after this, as does the blit below.
        this.ctx.barriers.aroundVendorCommands(cb);
        // The image has to be shown now that it is acquired: without a picture for it, the frame itself twice.
        long source = between != null ? between.handle : finishedImage;
        long swapchainImage = swapchainImages.getLong(imageIndex);
        this.ctx.barriers.acquiredToBlit(cb, swapchainImage);
        this.blit(cb, source, swapchainImage, Math.min(swapchainWidth, mainWidth),
                Math.min(swapchainHeight, mainHeight));
        this.ctx.barriers.blitToPresent(cb, swapchainImage);
        this.ctx.check(VK12.vkEndCommandBuffer(cb), "Failed to end command buffer");

        encoder.waitSemaphore(acquireSemaphore, 0, VK14.VK_PIPELINE_STAGE_2_BLIT_BIT);
        encoder.execute(cb);
        encoder.signalSemaphore(presentSemaphores[imageIndex], 0, VK14.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
        encoder.signalSemaphore(this.finished, ++this.finishedCount, VK14.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT);
        this.pending = new Between(imageIndex, presentSemaphores[imageIndex], this.finishedCount);

        // Vanilla reads this after presenting and refreshes it from the player's options before each extraction.
        if (between != null && SunflowerConfig.HANDLER.instance().limitGeneratedFrames) {
            Minecraft client = Minecraft.getInstance();
            VideoMode mode = client.getWindow().getActiveVideoMode();
            if (mode != null && mode.getRefreshRate() >= 2) {
                GameRenderState state = client.gameRenderer.gameRenderState();
                state.framerateLimit = Math.min(state.framerateLimit, (int) (mode.getRefreshRate() / 2));
            }
        }
    }

    /** Upside down, as vanilla's main target has row 0 at the bottom of the screen. */
    private void blit(VkCommandBuffer cb, long source, long swapchainImage, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
            region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.srcOffsets(1).set(width, height, 1);
            region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstOffsets(0).set(0, height, 0);
            region.dstOffsets(1).set(width, 0, 1);

            VK12.vkCmdBlitImage(cb, source, VK12.VK_IMAGE_LAYOUT_GENERAL, swapchainImage,
                    VK12.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, VK12.VK_FILTER_NEAREST);
        }
    }

    /**
     * In place of vanilla's {@code vkQueuePresentKHR}, after its submission.
     *
     * @return whether the image is going to be presented from here, so that vanilla must not do it
     */
    public boolean present(VkQueue queue, long swapchain, int imageIndex, long presentSemaphore) {
        Between between = this.pending;
        this.pending = null;
        if (between == null) {
            // Vanilla shows this frame itself, which has to come after the ones on their way.
            this.finishPresents();
            return false;
        }

        this.pacer.show(new FramePacer.Pair(queue, swapchain, between.imageIndex(), between.presentSemaphore(),
                imageIndex, presentSemaphore, between.finishedCount()));
        return true;
    }

    /** Waits until everything handed to {@link #present} is shown, as before the swapchain goes. */
    public void finishPresents() {
        this.pacer.awaitAtMost(0);
    }

    /** What presenting has returned since the last call, if it was anything else than success. */
    public int takePresentResult() {
        return this.pacer.takeResult();
    }

    public Stats stats() {
        return this.pacer.stats(this.isActive());
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pacer.close();
        this.ctx.queueForDestroy(() -> {
            VK12.vkDestroySemaphore(this.ctx.vkDevice(), this.finished, null);
            for (long semaphore : this.acquireSemaphores) {
                VK12.vkDestroySemaphore(this.ctx.vkDevice(), semaphore, null);
            }
        });
    }
}
