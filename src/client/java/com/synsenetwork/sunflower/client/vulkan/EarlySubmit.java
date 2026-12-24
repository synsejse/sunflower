package com.synsenetwork.sunflower.client.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreWaitInfo;

import java.nio.LongBuffer;

/**
 * Sends the GPU what a frame has recorded so far, with an optional wait. The rest of the frame goes out with
 * vanilla's own submission as usual: its ring of command pools, staging memory and destruction queues doesn't turn in
 * between, so everything that belongs to this frame stays valid.
 */
public final class EarlySubmit implements AutoCloseable {
    /** What vanilla's command encoder gets from a mixin. */
    public interface Encoder {
        void sunflower$submitEarly(long timelineSemaphore, long value);
    }

    /** What vanilla's staging memory gets from a mixin. */
    public interface Staging {
        /** Ends its command buffer, which is part of the submission. {@code beginSubmit} has to follow. */
        void sunflower$endCommands();
    }

    /** Vanilla's own patience with a submission. */
    private static final long TIMEOUT_NS = 5_000_000_000L;

    private final SunflowerVulkanContext ctx;
    private final long semaphore;
    private long submissions;
    private boolean closed;

    public EarlySubmit(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreTypeCreateInfo timeline = VkSemaphoreTypeCreateInfo.calloc(stack).sType$Default()
                    .semaphoreType(VK12.VK_SEMAPHORE_TYPE_TIMELINE);
            LongBuffer pSemaphore = stack.mallocLong(1);
            ctx.check(VK12.vkCreateSemaphore(ctx.vkDevice(),
                    VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(timeline), null, pSemaphore),
                    "Failed to create early submit semaphore");
            this.semaphore = pSemaphore.get(0);
        }
        ctx.label(VK12.VK_OBJECT_TYPE_SEMAPHORE, this.semaphore, "Sunflower early submit");
    }

    /**
     * Outside of any render pass. Later submissions on the same queue follow without a CPU wait.
     *
     * @return its number, for {@link #await}
     */
    public long submit() {
        this.ctx.submitEarly(this.semaphore, ++this.submissions);
        return this.submissions;
    }

    /** Outside of any render pass. Returns how long the CPU waited, in nanoseconds. */
    public long submitAndWait() {
        long submission = this.submit();
        long start = System.nanoTime();
        this.await(submission);
        return System.nanoTime() - start;
    }

    /** Waits until the GPU has finished it. Safe to call from any thread. */
    public void await(long submission) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int result = VK12.vkWaitSemaphores(this.ctx.vkDevice(), VkSemaphoreWaitInfo.calloc(stack).sType$Default()
                    .semaphoreCount(1)
                    .pSemaphores(stack.longs(this.semaphore))
                    .pValues(stack.longs(submission)), TIMEOUT_NS);
            this.ctx.check(result, "Failed to wait for an early submission");
            if (result == VK12.VK_TIMEOUT) {
                throw new IllegalStateException("The GPU has not finished an early submission within 5 s");
            }
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.ctx.queueForDestroy(() -> VK12.vkDestroySemaphore(this.ctx.vkDevice(), this.semaphore, null));
    }
}
