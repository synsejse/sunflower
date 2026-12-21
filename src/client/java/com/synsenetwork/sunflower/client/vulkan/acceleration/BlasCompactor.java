package com.synsenetwork.sunflower.client.vulkan.acceleration;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCopyAccelerationStructureInfoKHR;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Asynchronously compacts built BLASes without stalling the CPU. After a frame records BLAS builds, this class
 * queries their compacted sizes into a per-batch query pool, polls non-blockingly on subsequent frames, and copies each
 * ready BLAS into a right-sized {@link AccelerationStructure}.
 */
public final class BlasCompactor implements AutoCloseable {
    /** Only ordinary batches return to the cache, after their frame retires. */
    private static final int POOLED_QUERIES = 256;
    private static final int MAX_POOLS = 2 * SunflowerVulkanContext.FRAMES_IN_FLIGHT;
    private static final int LONGS_PER_QUERY_RESULT = 2;
    private static final long QUERY_RESULT_STRIDE_BYTES = LONGS_PER_QUERY_RESULT * Long.BYTES;

    /** A BLAS built with {@code ALLOW_COMPACTION}, whose owner takes the compacted copy in its place. */
    public interface Target {
        AccelerationStructure structure();

        /** False once the owner has closed the structure, which then isn't copied. */
        boolean isLive();

        /** The copy, or the same structure when a copy wouldn't be smaller. A replaced original is closed already. */
        void compacted(AccelerationStructure structure);
    }

    private record Batch(long queryPool, List<? extends Target> targets) {
    }

    private final SunflowerVulkanContext ctx;
    /** Of the copies, for the validation layers and memory reports. */
    private final String label;
    private final Deque<Long> available = new ArrayDeque<>();
    private boolean closed;
    private final Deque<Batch> pending = new ArrayDeque<>();

    public BlasCompactor(SunflowerVulkanContext ctx, String label) {
        this.ctx = ctx;
        this.label = label;
    }

    /**
     * Records compacted-size queries for newly built BLASes. The caller must place a memory barrier between the BLAS
     * build command and this call.
     */
    public void enqueue(VkCommandBuffer cb, List<? extends Target> targets) {
        if (targets.isEmpty()) {
            return;
        }

        long queryPool = targets.size() <= POOLED_QUERIES && !this.available.isEmpty()
                ? this.available.removeFirst() : this.createPool(Math.max(POOLED_QUERIES, targets.size()));
        // hostQueryReset is required by RenderPearl's Vulkan 1.2 feature set.
        VK12.vkResetQueryPool(this.ctx.vkDevice(), queryPool, 0, targets.size());

        LongBuffer handles = MemoryUtil.memAllocLong(targets.size());
        try {
            for (int i = 0; i < targets.size(); i++) {
                handles.put(i, targets.get(i).structure().handle);
            }

            KHRAccelerationStructure.vkCmdWriteAccelerationStructuresPropertiesKHR(
                    cb, handles, KHRAccelerationStructure.VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR,
                    queryPool, 0);
        } finally {
            MemoryUtil.memFree(handles);
        }

        this.pending.addLast(new Batch(queryPool, List.copyOf(targets)));
    }

    private long createPool(int count) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pPool = stack.mallocLong(1);
            VkQueryPoolCreateInfo poolInfo = VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(KHRAccelerationStructure.VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR)
                    .queryCount(count);
            this.ctx.check(VK12.vkCreateQueryPool(this.ctx.vkDevice(), poolInfo, null, pPool),
                    "Failed to create BLAS compaction query pool");
            return pPool.get(0);
        }
    }

    /**
     * Polls completed query batches without waiting and records compacting copies for every BLAS still alive.
     * Replaced originals are queued for deferred destruction.
     */
    public boolean compactReady(VkCommandBuffer cb) {
        boolean changed = false;
        while (!this.pending.isEmpty()) {
            Batch batch = this.pending.peekFirst();
            int count = batch.targets.size();
            LongBuffer results = MemoryUtil.memAllocLong(count * LONGS_PER_QUERY_RESULT);

            try {
                int status = VK12.vkGetQueryPoolResults(
                        this.ctx.vkDevice(), batch.queryPool, 0, count, results, QUERY_RESULT_STRIDE_BYTES,
                        VK12.VK_QUERY_RESULT_64_BIT | VK12.VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
                if (status == VK12.VK_NOT_READY) {
                    return changed;
                }
                this.ctx.check(status, "Failed to read BLAS compaction query results");

                for (int i = 0; i < count; i++) {
                    if (results.get(i * LONGS_PER_QUERY_RESULT + 1) == 0) {
                        return changed;
                    }
                }

                this.pending.removeFirst();
                changed |= this.recordCompactions(cb, batch, results);
            } finally {
                MemoryUtil.memFree(results);
            }

            long finishedPool = batch.queryPool;
            this.ctx.queueForDestroy(() -> {
                if (!this.closed && count <= POOLED_QUERIES && this.available.size() < MAX_POOLS) {
                    this.available.addLast(finishedPool);
                } else {
                    VK12.vkDestroyQueryPool(this.ctx.vkDevice(), finishedPool, null);
                }
            });
        }
        return changed;
    }

    private boolean recordCompactions(VkCommandBuffer cb, Batch batch, LongBuffer results) {
        boolean changed = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCopyAccelerationStructureInfoKHR copyInfo = VkCopyAccelerationStructureInfoKHR.calloc(stack)
                    .sType$Default()
                    .mode(KHRAccelerationStructure.VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR);

            for (int i = 0; i < batch.targets.size(); i++) {
                Target target = batch.targets.get(i);
                if (!target.isLive()) {
                    continue;
                }

                AccelerationStructure original = target.structure();
                long compactedSizeBytes = results.get(i * LONGS_PER_QUERY_RESULT);
                if (compactedSizeBytes <= 0 || compactedSizeBytes >= original.sizeBytes) {
                    target.compacted(original);
                    continue;
                }

                AccelerationStructure compacted = new AccelerationStructure(this.ctx, this.label,
                        KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, compactedSizeBytes);
                copyInfo.src(original.handle).dst(compacted.handle);
                KHRAccelerationStructure.vkCmdCopyAccelerationStructureKHR(cb, copyInfo);

                original.close();
                target.compacted(compacted);
                changed = true;
            }
        }
        return changed;
    }

    public int pendingCount() {
        int count = 0;
        for (Batch batch : this.pending) {
            count += batch.targets.size();
        }
        return count;
    }

    public void clear() {
        for (Batch batch : this.pending) {
            long pool = batch.queryPool;
            this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), pool, null));
        }
        this.pending.clear();
    }

    @Override
    public void close() {
        this.closed = true;
        this.clear();
        while (!this.available.isEmpty()) {
            long pool = this.available.removeFirst();
            this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), pool, null));
        }
    }
}
