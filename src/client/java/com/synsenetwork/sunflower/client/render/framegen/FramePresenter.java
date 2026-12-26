package com.synsenetwork.sunflower.client.render.framegen;

import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.hdr.HdrOutput;
import com.synsenetwork.sunflower.client.vulkan.EarlySubmit;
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

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/**
 * Puts generated pictures on screen before each traced frame. Vanilla owns the swapchain and shows one image of it per
 * frame, so {@code VulkanGpuSurfaceMixin} calls in here where it acquires, fills and presents that image: more images
 * get the pictures of {@link FrameGenerator}, and {@link FramePacer} presents them all.
 *
 * <p>Up to two frames have images on their way, on top of the one that vanilla acquires for the next. A swapchain is
 * only bound to hand out as many images at a time as it has more than the surface's minimum, so it is made with more
 * while the setting is on. Some surfaces have too few for that, and a frame then waits for images of the one before,
 * which is why the GPU gets everything else first.
 *
 * <p>Render thread only, except for {@link #exclusively}.
 */
public final class FramePresenter implements AutoCloseable {
    private static final int FRAMES_ON_THEIR_WAY = 2;
    private static final int NO_IMAGE = -1;
    private static final long ACQUIRE_RETRY_NS = 50_000;

    /**
     * For F3.
     *
     * @param multiplier     pictures on screen per traced frame, or 0 if the setting is off or the device can't do it
     * @param shownPerSecond presents per second, generated ones included
     * @param offPaceMs      mean absolute distance of the traced presents from where even steps would have put them
     * @param peakMs         largest such distance in the last complete second
     * @param lateFrames     traced presents over 1 ms past their scheduled time in that second
     */
    public record Stats(int multiplier, double shownPerSecond, double offPaceMs, double peakMs, int lateFrames) {
        public boolean enabled() {
            return this.multiplier > 0;
        }
    }

    private final SunflowerVulkanContext ctx;
    private final FrameGenerator generator;
    private final HdrOutput hdr;
    private final EarlySubmit submissions;
    private final FramePacer pacer;
    /**
     * What the images of generated pictures are acquired with, in turns. Vanilla waits for the frame before the last
     * one before it starts a new one, so that one's semaphores are free again.
     */
    private final long[] acquireSemaphores =
            new long[FRAMES_ON_THEIR_WAY * (SunflowerConfig.MAX_FRAME_MULTIPLIER - 1)];
    private int acquireTurn;
    /** How many generated pictures per frame the swapchain was to have images for, and has them for. */
    private int askedPictures;
    private int picturesPerFrame;
    /** Whether the surface can't have as many images as this takes. */
    private @Nullable String spareImageFailure;
    private @Nullable String skippedFrame;
    /** The generated pictures of the frame that vanilla is about to present. */
    private List<FramePacer.Generated> pending = List.of();
    private boolean closed;

    /** @param hdr what makes the finished frame for an HDR display, which is then shown in place of vanilla's */
    public FramePresenter(SunflowerVulkanContext ctx, FrameGenerator generator, HdrOutput hdr) {
        this.ctx = ctx;
        this.generator = generator;
        this.hdr = hdr;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pSemaphore = stack.mallocLong(1);
            for (int i = 0; i < this.acquireSemaphores.length; i++) {
                ctx.check(VK12.vkCreateSemaphore(ctx.vkDevice(), VkSemaphoreCreateInfo.calloc(stack).sType$Default(),
                        null, pSemaphore), "Failed to create frame generation semaphore");
                this.acquireSemaphores[i] = pSemaphore.get(0);
            }
        }

        this.submissions = new EarlySubmit(ctx);
        this.pacer = new FramePacer(this.submissions);
    }

    /** How many generated pictures per frame the settings ask for and the device can make. */
    private int wantedPictures() {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (this.closed || !config.enabled || !config.frameGeneration
                || !this.generator.isAvailable(config.frameGenerator)) {
            return 0;
        }
        int most = Math.min(this.generator.maxPictures(config.frameGenerator),
                SunflowerConfig.MAX_FRAME_MULTIPLIER - 1);
        return Math.clamp(config.frameMultiplier - 1, 1, most);
    }

    /** Whether the frames that are traced from now on get generated pictures before them. */
    public boolean isActive() {
        return this.wantedPictures() > 0 && this.picturesPerFrame > 0;
    }

    /** Why the swapchain shows no generated frames, or {@code null} if it does or could. */
    public @Nullable String presentationIssue() {
        if (this.spareImageFailure != null) {
            return this.spareImageFailure;
        }
        return this.picturesPerFrame > 0 ? this.skippedFrame : "waiting for swapchain recreation";
    }

    /** Why the display can't take generated frames, for the player, or {@code null} if it can. */
    public @Nullable String whyNot() {
        return this.spareImageFailure;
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
        this.picturesPerFrame = 0;
        this.spareImageFailure = null;
        this.skippedFrame = null;
        int pictures = this.wantedPictures();
        this.askedPictures = pictures;
        if (pictures == 0) {
            return vanillaCount;
        }

        // One frame's images and the next one's, less the one that every swapchain can hand out.
        int least = surfaceMinimum + pictures + 1;
        if (surfaceMaximum != 0 && least > surfaceMaximum) {
            Sunflower.LOGGER.warn("No frame generation: it takes {} swapchain images, and the surface has {} at most",
                    least, surfaceMaximum);
            this.spareImageFailure = "needs " + least + " swapchain images, surface allows " + surfaceMaximum;
            return vanillaCount;
        }

        this.picturesPerFrame = pictures;
        int enough = Math.max(vanillaCount, surfaceMinimum + FRAMES_ON_THEIR_WAY * (pictures + 1));
        return surfaceMaximum == 0 ? enough : Math.min(enough, surfaceMaximum);
    }

    /** Whether the swapchain was made for another state of the settings, with too few images or more than needed. */
    public boolean wantsOtherSwapchain() {
        return this.wantedPictures() != this.askedPictures;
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
            // Some drivers call it a timeout even if they weren't to wait at all.
            boolean noneFree = result == VK12.VK_NOT_READY || result == VK12.VK_TIMEOUT;
            if (!noneFree || timeoutNs == 0) {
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
     * the pictures before it and blits each to an image of its own, if the frame has any coming.
     *
     * @param swapchainImages   all of them
     * @param presentSemaphores vanilla's, one per image
     * @param mainColorImage    what vanilla is about to blit, {@code mainWidth} by {@code mainHeight}
     */
    public void showBetween(VulkanCommandEncoder encoder, long swapchain, LongList swapchainImages,
                            long[] presentSemaphores, int swapchainWidth, int swapchainHeight, long mainColorImage,
                            long mainColorView, int mainWidth, int mainHeight) {
        this.pending = List.of();
        this.skippedFrame = null;
        if (this.closed || !this.generator.isReady(mainWidth, mainHeight)) {
            return;
        }
        if (this.picturesPerFrame == 0) {
            this.generator.skipFrame();
            return;
        }

        VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();
        // Vanilla has just drawn its HUD. An HDR display gets another image than the main target, which the vendor
        // has to read then, and which vanilla's blit shows next without writing it again.
        long finishedImage = mainColorImage;
        if (this.hdr.display.isHdr()) {
            finishedImage = this.hdr.present(cb, mainColorImage, mainColorView);
            this.ctx.barriers.aroundVendorCommands(cb);
        } else {
            this.ctx.barriers.full(cb);
        }
        this.ctx.profiler.mark(cb, Section.GAPS, "HUD and display encoding");
        this.ctx.check(VK12.vkEndCommandBuffer(cb), "Failed to end command buffer");
        encoder.execute(cb);

        // The GPU has the frame to do while this waits for images.
        this.submissions.submit();
        // The frame before the last one gives its images back, which this one takes.
        this.pacer.awaitAtMost(1);
        List<FramePacer.Generated> pictures = new ArrayList<>(this.picturesPerFrame);
        for (int index = 1; index <= this.picturesPerFrame; index++) {
            long acquireSemaphore = this.acquireSemaphores[this.acquireTurn];
            int imageIndex = this.acquireForPicture(swapchain, acquireSemaphore);
            if (imageIndex == NO_IMAGE) {
                this.generator.skipFrame();
                break;
            }
            this.acquireTurn = (this.acquireTurn + 1) % this.acquireSemaphores.length;

            cb = encoder.allocateAndBeginTransientCommandBuffer();
            if (index > 1) {
                // This one overwrites the picture that the blit below still copies from.
                this.ctx.barriers.aroundVendorCommands(cb);
            }
            SunflowerImage between = this.generator.record(cb, finishedImage, index, this.picturesPerFrame);
            // Vanilla reads its main target again after this, as does the blit below.
            this.ctx.barriers.aroundVendorCommands(cb);
            // The image has to be shown now that it is acquired: without a picture for it, the frame itself again.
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
            pictures.add(new FramePacer.Generated(imageIndex, presentSemaphores[imageIndex],
                    this.submissions.submit()));
        }
        this.pending = pictures;

        if (this.generator.lastGenerated() != null && SunflowerConfig.HANDLER.instance().limitGeneratedFrames) {
            this.limitToDisplay(this.picturesPerFrame + 1);
        }
    }

    /**
     * Has vanilla trace no more frames than the display can show with {@code multiplier} pictures each. Vanilla reads
     * its limit after presenting and refreshes it from the player's options before each extraction.
     */
    private void limitToDisplay(int multiplier) {
        Minecraft client = Minecraft.getInstance();
        VideoMode mode = client.getWindow().getActiveVideoMode();
        if (mode == null || mode.getRefreshRate() < multiplier) {
            return;
        }
        GameRenderState state = client.gameRenderer.gameRenderState();
        state.framerateLimit = Math.min(state.framerateLimit, (int) (mode.getRefreshRate() / multiplier));
    }

    /** @return {@link #NO_IMAGE} if there is something wrong with the swapchain, as vanilla is about to find out */
    private int acquireForPicture(long swapchain, long semaphore) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pImageIndex = stack.mallocInt(1);
            int result = this.acquire(this.ctx.vkDevice(), swapchain, FramePacer.TIMEOUT_NS, semaphore,
                    VK12.VK_NULL_HANDLE, pImageIndex);
            if (result != VK12.VK_SUCCESS && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                this.skippedFrame = "swapchain image acquisition returned " + result;
                return NO_IMAGE;
            }
            return pImageIndex.get(0);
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
        List<FramePacer.Generated> generated = this.pending;
        this.pending = List.of();
        if (generated.isEmpty()) {
            // Vanilla shows this frame itself, which has to come after the ones on their way.
            this.finishPresents();
            return false;
        }

        this.pacer.show(new FramePacer.Frame(queue, swapchain, generated, imageIndex, presentSemaphore));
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
        return this.pacer.stats(this.isActive() ? this.picturesPerFrame + 1 : 0);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.pacer.close();
        this.submissions.close();
        this.ctx.queueForDestroy(() -> {
            for (long semaphore : this.acquireSemaphores) {
                VK12.vkDestroySemaphore(this.ctx.vkDevice(), semaphore, null);
            }
        });
    }
}
