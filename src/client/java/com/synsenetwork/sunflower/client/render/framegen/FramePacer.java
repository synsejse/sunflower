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

    private volatile double averageShownNs;
    private volatile double averageOffPaceNs;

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
        synchronized (this.waiting) {
            while (this.unfinishedPairs > pairCount) {
                try {
                    this.waiting.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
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

    /** How many pictures a second were shown lately, generated ones included. */
    double shownPerSecond() {
        double shownNs = this.averageShownNs;
        return shownNs > 0 ? NS_PER_SECOND / shownNs : 0;
    }

    /** How far off the middle between two generated pictures the traced ones were shown lately. */
    double offPaceMs() {
        return this.averageOffPaceNs / NS_PER_MS;
    }

    private void run() {
        long lastBetweenNs = 0;
        double frameNs = 0;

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
                long betweenNs = System.nanoTime();
                this.present(pair, pair.betweenIndex(), pair.betweenSemaphore());

                long sinceLastNs = betweenNs - lastBetweenNs;
                if (lastBetweenNs != 0 && sinceLastNs < MAX_FRAME_NS) {
                    frameNs = frameNs == 0 ? sinceLastNs : frameNs + (sinceLastNs - frameNs) * AVERAGE_WEIGHT;
                }
                lastBetweenNs = betweenNs;

                long frameDueNs = betweenNs + (long) (frameNs / 2);
                this.sleepUntil(frameDueNs);
                long frameShownNs = System.nanoTime();
                this.present(pair, pair.frameIndex(), pair.frameSemaphore());

                this.averageShownNs = frameNs / 2;
                this.averageOffPaceNs += (frameShownNs - frameDueNs - this.averageOffPaceNs) * AVERAGE_WEIGHT;
            } catch (RuntimeException e) {
                // The render thread waits for every pair, so this thread has to go on.
                Sunflower.LOGGER.error("Failed to show a generated frame", e);
                this.keepWorst(VK12.VK_ERROR_UNKNOWN);
            } finally {
                synchronized (this.waiting) {
                    this.unfinishedPairs--;
                    this.waiting.notifyAll();
                }
            }
        }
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

    private void present(Pair pair, int imageIndex, long semaphore) {
        int result = this.exclusively(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                return KHRSwapchain.vkQueuePresentKHR(pair.queue(), VkPresentInfoKHR.calloc(stack).sType$Default()
                        .pWaitSemaphores(stack.longs(semaphore))
                        .swapchainCount(1)
                        .pSwapchains(stack.longs(pair.swapchain()))
                        .pImageIndices(stack.ints(imageIndex)));
            }
        });
        if (result != VK12.VK_SUCCESS) {
            this.keepWorst(result);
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

        try {
            this.thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
