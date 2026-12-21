package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSemaphoreWaitInfo;

import java.util.ArrayDeque;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;

/**
 * Shows the two pictures of each frame at their times, on a thread of its own: the generated one as soon as the GPU has
 * finished it, and the traced one half a frame later. The render thread can't wait for either, as it has to get the
 * next frame to the GPU in the meantime.
 *
 * <p>Vulkan lets only one thread at a time use a queue or a swapchain. {@link #exclusively} is for whatever the render
 * thread does with either while pairs are on their way.
 */
final class FramePacer implements AutoCloseable {
    /** Vanilla's own patience with a submission. */
    static final long TIMEOUT_NS = 5_000_000_000L;
    /** After a longer gap, as a hitch or a pause leaves, the next frame says nothing about the rate. */
    private static final double MAX_FRAME_NS = 250_000_000;
    /** The share that each frame has in the averages. */
    private static final double AVERAGE_WEIGHT = 0.1;
    private static final double NS_PER_MS = 1_000_000;
    private static final double NS_PER_SECOND = 1_000_000_000;

    /**
     * The two swapchain images of one frame. Both are filled by the same submission and wait for their semaphores.
     *
     * @param finishedCount what the pacer's timeline semaphore counts to once the generated picture is ready
     */
    record Pair(VkQueue queue, long swapchain, int betweenIndex, long betweenSemaphore, int frameIndex,
                long frameSemaphore, long finishedCount) {
    }

    private final SunflowerVulkanContext ctx;
    /** A timeline semaphore that the render thread's submissions count up. */
    private final long finished;
    private final ReentrantLock queueAndSwapchain = new ReentrantLock();
    /** Guarded by itself, as are the three fields after it. */
    private final ArrayDeque<Pair> waiting = new ArrayDeque<>();
    /** Those waiting and the one being shown. */
    private int unfinishedPairs;
    private int worstResult = VK12.VK_SUCCESS;
    private boolean stops;
    private final Thread thread = new Thread(this::run, "Sunflower frame pacer");

    // Owned by the pacer thread while any pair is outstanding. The render thread only resets it after draining.
    private long lastBetweenNs;
    private long lastTracedNs;
    private double frameNs;
    private long windowStartNs;
    private double peakErrorNs;
    private int lateFrames;
    private volatile double averageOffPaceNs;
    private volatile double averageShownNs;
    private volatile double lastPeakMs;
    private volatile int lastLateFrames;

    FramePacer(SunflowerVulkanContext ctx, long finishedSemaphore) {
        this.ctx = ctx;
        this.finished = finishedSemaphore;
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /** Runs something that uses vanilla's queue or swapchain while this thread stays off both. */
    int exclusively(IntSupplier work) {
        this.queueAndSwapchain.lock();
        try {
            return work.getAsInt();
        } finally {
            this.queueAndSwapchain.unlock();
        }
    }

    /** Render thread only. The pairs are shown in this order. */
    void show(Pair pair) {
        synchronized (this.waiting) {
            this.waiting.add(pair);
            this.unfinishedPairs++;
            this.waiting.notifyAll();
        }
    }

    /** Waits until all but this many pairs have been shown in full. */
    void awaitAtMost(int pairCount) {
        // An interrupt cannot give the swapchain back while a present still uses it.
        boolean interrupted = false;
        synchronized (this.waiting) {
            while (this.unfinishedPairs > pairCount) {
                try {
                    this.waiting.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (pairCount == 0 && this.lastBetweenNs != 0) {
                this.resetTiming();
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    boolean isIdle() {
        synchronized (this.waiting) {
            return this.unfinishedPairs == 0;
        }
    }

    /** What presenting has returned since the last call, if it was anything else than success. */
    int takeResult() {
        synchronized (this.waiting) {
            int result = this.worstResult;
            this.worstResult = VK12.VK_SUCCESS;
            return result;
        }
    }

    FramePresenter.Stats stats(boolean active) {
        double interval = this.averageShownNs;
        return new FramePresenter.Stats(active, interval > 0 ? NS_PER_SECOND / interval : 0,
                this.averageOffPaceNs / NS_PER_MS, this.lastPeakMs, this.lastLateFrames);
    }

    /** The next pair starts a new sequence after a non-generated frame, swapchain change or hitch. */
    private void resetTiming() {
        this.lastBetweenNs = 0;
        this.lastTracedNs = 0;
        this.frameNs = 0;
        this.windowStartNs = 0;
        this.peakErrorNs = 0;
        this.lateFrames = 0;
        this.averageShownNs = 0;
        this.averageOffPaceNs = 0;
        this.lastPeakMs = 0;
        this.lastLateFrames = 0;
    }

    private void run() {
        while (true) {
            Pair pair;
            synchronized (this.waiting) {
                while (this.waiting.isEmpty() && !this.stops) {
                    try {
                        this.waiting.wait();
                    } catch (InterruptedException e) {
                        // Only close() ends this thread, after the last pair.
                    }
                }
                if (this.waiting.isEmpty()) {
                    return;
                }
                pair = this.waiting.poll();
            }

            try {
                this.awaitGpu(pair.finishedCount());
                long betweenNs = this.present(pair, pair.betweenIndex(), pair.betweenSemaphore());
                long dueNs = this.tracedDeadline(betweenNs);
                this.sleepUntil(dueNs);
                this.lastTracedNs = this.present(pair, pair.frameIndex(), pair.frameSemaphore());
                if (this.frameNs > 0 && this.lastTracedNs - dueNs > NS_PER_MS) {
                    this.lateFrames++;
                }
            } catch (RuntimeException e) {
                // The render thread waits for every pair, so this thread has to go on.
                Sunflower.LOGGER.error("Failed to show a generated frame", e);
                this.resetTiming();
                this.keepWorst(VK12.VK_ERROR_UNKNOWN);
            } finally {
                synchronized (this.waiting) {
                    this.unfinishedPairs--;
                    this.waiting.notifyAll();
                }
            }
        }
    }

    /** The next generated present tells us where the preceding traced present should have landed. */
    private long tracedDeadline(long betweenNs) {
        long interval = betweenNs - this.lastBetweenNs;
        if (this.lastBetweenNs == 0 || interval >= MAX_FRAME_NS) {
            this.resetTiming();
            this.lastBetweenNs = betweenNs;
            this.windowStartNs = betweenNs;
            return betweenNs;
        }

        // The first pair was presented back to back because there was no rate to predict yet.
        if (this.frameNs > 0) {
            double error = Math.abs((this.lastTracedNs - this.lastBetweenNs) - interval / 2.0);
            this.averageOffPaceNs += (error - this.averageOffPaceNs) * AVERAGE_WEIGHT;
            this.peakErrorNs = Math.max(this.peakErrorNs, error);
        }
        if (betweenNs - this.windowStartNs >= NS_PER_SECOND) {
            this.lastPeakMs = this.peakErrorNs / NS_PER_MS;
            this.lastLateFrames = this.lateFrames;
            this.windowStartNs = betweenNs;
            this.peakErrorNs = 0;
            this.lateFrames = 0;
        }

        this.lastBetweenNs = betweenNs;
        this.frameNs = this.frameNs == 0 ? interval : this.frameNs + (interval - this.frameNs) * AVERAGE_WEIGHT;
        this.averageShownNs = this.frameNs / 2;
        return betweenNs + (long) this.averageShownNs;
    }

    private void awaitGpu(long finishedCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int result = VK12.vkWaitSemaphores(this.ctx.vkDevice(), VkSemaphoreWaitInfo.calloc(stack).sType$Default()
                    .semaphoreCount(1)
                    .pSemaphores(stack.longs(this.finished))
                    .pValues(stack.longs(finishedCount)), TIMEOUT_NS);
            if (result != VK12.VK_SUCCESS) {
                this.keepWorst(result == VK12.VK_TIMEOUT ? VK12.VK_ERROR_DEVICE_LOST : result);
            }
        }
    }

    /** Time the queue call itself, including any wait for the queue lock in the measured lateness. */
    private long present(Pair pair, int imageIndex, long semaphore) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPresentInfoKHR info = VkPresentInfoKHR.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(semaphore))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(pair.swapchain()))
                    .pImageIndices(stack.ints(imageIndex));
            int result;
            long submittedNs;
            this.queueAndSwapchain.lock();
            try {
                submittedNs = System.nanoTime();
                result = KHRSwapchain.vkQueuePresentKHR(pair.queue(), info);
            } finally {
                this.queueAndSwapchain.unlock();
            }
            if (result != VK12.VK_SUCCESS) {
                this.keepWorst(result);
            }
            return submittedNs;
        }
    }

    /** An error counts for more than a swapchain that no longer fits, and the first error for more than later ones. */
    private void keepWorst(int result) {
        synchronized (this.waiting) {
            boolean isFirstError = result < VK12.VK_SUCCESS && this.worstResult >= VK12.VK_SUCCESS;
            if (isFirstError || this.worstResult == VK12.VK_SUCCESS) {
                this.worstResult = result;
            }
        }
    }

    private void sleepUntil(long dueNs) {
        long leftNs = dueNs - System.nanoTime();
        while (leftNs > 0) {
            LockSupport.parkNanos(leftNs);
            leftNs = dueNs - System.nanoTime();
        }
    }

    /** Shows what is left first. */
    @Override
    public void close() {
        synchronized (this.waiting) {
            if (this.stops) {
                return;
            }
            this.stops = true;
            this.waiting.notifyAll();
        }

        boolean interrupted = false;
        while (this.thread.isAlive()) {
            try {
                this.thread.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
