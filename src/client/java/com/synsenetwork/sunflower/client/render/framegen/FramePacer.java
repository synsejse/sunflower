package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.EarlySubmit;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;

/**
 * Shows the pictures of each frame at their times, on a thread of its own: the first generated one as soon as the GPU
 * has finished it, and the others in even steps after it, with the traced one last. The render thread can't wait for
 * them, as it has to get the next frame to the GPU in the meantime.
 *
 * <p>Vulkan lets only one thread at a time use a queue or a swapchain. {@link #exclusively} is for whatever the render
 * thread does with either while frames are on their way.
 */
final class FramePacer implements AutoCloseable {
    /** Vanilla's own patience with a submission. */
    static final long TIMEOUT_NS = 5_000_000_000L;
    /** After a longer gap, as a hitch or a pause leaves, the next frame says nothing about the rate. */
    private static final double MAX_FRAME_NS = 250_000_000;
    /** The share that each frame has in the averages. */
    private static final double AVERAGE_WEIGHT = 0.1;
    /**
     * A frame that takes less than this share of the average gets its pictures shown at its own pace. The next frame
     * waits for them, and at the pace of slow frames, fast ones could hardly get faster.
     */
    private static final double CATCH_UP_SHARE = 0.8;
    private static final double NS_PER_MS = 1_000_000;
    private static final double NS_PER_SECOND = 1_000_000_000;

    /**
     * A generated picture in its swapchain image.
     *
     * @param semaphore  what presenting it waits for
     * @param submission what fills the image, by its number in {@link EarlySubmit}
     */
    record Generated(int imageIndex, long semaphore, long submission) {
    }

    /**
     * What one traced frame puts on screen.
     *
     * @param generated       at least one, in the order they are shown
     * @param imageIndex      where the traced picture is, which comes after them
     * @param tracedSemaphore what presenting that one waits for
     */
    record Frame(VkQueue queue, long swapchain, List<Generated> generated, int imageIndex, long tracedSemaphore) {
    }

    /** What the render thread fills the images with. */
    private final EarlySubmit submissions;
    private final ReentrantLock queueAndSwapchain = new ReentrantLock();
    /** Guarded by itself, as are the three fields after it. */
    private final ArrayDeque<Frame> waiting = new ArrayDeque<>();
    /** Those waiting and the one being shown. */
    private int unfinishedFrames;
    private int worstResult = VK12.VK_SUCCESS;
    private boolean stops;
    private final Thread thread = new Thread(this::run, "Sunflower frame pacer");

    // Owned by the pacer thread while any frame is outstanding. The render thread only resets it after draining.
    /** When the first picture of the last frame was presented. */
    private long lastFirstNs;
    private long lastTracedNs;
    private double frameNs;
    private long windowStartNs;
    private double peakErrorNs;
    private int lateFrames;
    private volatile double averageOffPaceNs;
    private volatile double averageShownNs;
    private volatile double lastPeakMs;
    private volatile int lastLateFrames;

    FramePacer(EarlySubmit submissions) {
        this.submissions = submissions;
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

    /** Render thread only. The frames are shown in this order. */
    void show(Frame frame) {
        synchronized (this.waiting) {
            this.waiting.add(frame);
            this.unfinishedFrames++;
            this.waiting.notifyAll();
        }
    }

    /** Waits until all but this many frames have been shown in full. */
    void awaitAtMost(int frameCount) {
        // An interrupt cannot give the swapchain back while a present still uses it.
        boolean interrupted = false;
        synchronized (this.waiting) {
            while (this.unfinishedFrames > frameCount) {
                try {
                    this.waiting.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (frameCount == 0 && this.lastFirstNs != 0) {
                this.resetTiming();
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    boolean isIdle() {
        synchronized (this.waiting) {
            return this.unfinishedFrames == 0;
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

    /** @param multiplier how many pictures the display gets per traced frame, or 0 while nothing is generated */
    FramePresenter.Stats stats(int multiplier) {
        double interval = this.averageShownNs;
        return new FramePresenter.Stats(multiplier, interval > 0 ? NS_PER_SECOND / interval : 0,
                this.averageOffPaceNs / NS_PER_MS, this.lastPeakMs, this.lastLateFrames);
    }

    /** The next frame starts a new sequence after one that got no pictures, a swapchain change or a hitch. */
    private void resetTiming() {
        this.lastFirstNs = 0;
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
            Frame frame;
            synchronized (this.waiting) {
                while (this.waiting.isEmpty() && !this.stops) {
                    try {
                        this.waiting.wait();
                    } catch (InterruptedException e) {
                        // Only close() ends this thread, after the last frame.
                    }
                }
                if (this.waiting.isEmpty()) {
                    return;
                }
                frame = this.waiting.poll();
            }

            try {
                this.present(frame);
            } catch (RuntimeException e) {
                // The render thread waits for every frame, so this thread has to go on.
                Sunflower.LOGGER.error("Failed to show a generated frame", e);
                this.resetTiming();
                this.keepWorst(VK12.VK_ERROR_UNKNOWN);
            } finally {
                synchronized (this.waiting) {
                    this.unfinishedFrames--;
                    this.waiting.notifyAll();
                }
            }
        }
    }

    private void present(Frame frame) {
        List<Generated> generated = frame.generated();
        Generated first = generated.getFirst();
        this.submissions.await(first.submission());
        long firstNs = this.present(frame, first.imageIndex(), first.semaphore());

        long stepNs = this.stepAfter(firstNs, generated.size());
        for (int i = 1; i < generated.size(); i++) {
            Generated next = generated.get(i);
            this.submissions.await(next.submission());
            this.sleepUntil(firstNs + i * stepNs);
            this.present(frame, next.imageIndex(), next.semaphore());
        }

        long dueNs = firstNs + generated.size() * stepNs;
        this.sleepUntil(dueNs);
        this.lastTracedNs = this.present(frame, frame.imageIndex(), frame.tracedSemaphore());
        if (this.frameNs > 0 && this.lastTracedNs - dueNs > NS_PER_MS) {
            this.lateFrames++;
        }
    }

    /**
     * How far apart to show the pictures of a frame whose first one has just been presented, or 0 while there is no
     * rate to predict yet. That first present also tells where the traced one before it should have landed.
     */
    private long stepAfter(long firstNs, int generatedCount) {
        long interval = firstNs - this.lastFirstNs;
        if (this.lastFirstNs == 0 || interval >= MAX_FRAME_NS) {
            this.resetTiming();
            this.lastFirstNs = firstNs;
            this.windowStartNs = firstNs;
            return 0;
        }

        // The first frame was presented back to back because there was no rate to predict yet.
        int pictureCount = generatedCount + 1;
        if (this.frameNs > 0) {
            double evenNs = (double) interval * generatedCount / pictureCount;
            double error = Math.abs((this.lastTracedNs - this.lastFirstNs) - evenNs);
            this.averageOffPaceNs += (error - this.averageOffPaceNs) * AVERAGE_WEIGHT;
            this.peakErrorNs = Math.max(this.peakErrorNs, error);
        }
        if (firstNs - this.windowStartNs >= NS_PER_SECOND) {
            this.lastPeakMs = this.peakErrorNs / NS_PER_MS;
            this.lastLateFrames = this.lateFrames;
            this.windowStartNs = firstNs;
            this.peakErrorNs = 0;
            this.lateFrames = 0;
        }

        this.lastFirstNs = firstNs;
        this.frameNs = this.frameNs == 0 ? interval : this.frameNs + (interval - this.frameNs) * AVERAGE_WEIGHT;
        this.averageShownNs = this.frameNs / pictureCount;
        double paceNs = interval < this.frameNs * CATCH_UP_SHARE ? interval : this.frameNs;
        return (long) (paceNs / pictureCount);
    }

    /** Time the queue call itself, including any wait for the queue lock in the measured lateness. */
    private long present(Frame frame, int imageIndex, long semaphore) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPresentInfoKHR info = VkPresentInfoKHR.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(semaphore))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(frame.swapchain()))
                    .pImageIndices(stack.ints(imageIndex));
            int result;
            long submittedNs;
            this.queueAndSwapchain.lock();
            try {
                submittedNs = System.nanoTime();
                result = KHRSwapchain.vkQueuePresentKHR(frame.queue(), info);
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
