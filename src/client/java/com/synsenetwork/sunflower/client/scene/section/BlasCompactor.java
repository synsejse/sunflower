package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import net.minecraft.client.renderer.chunk.SectionMesh;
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
import java.util.Map;

/**
 * Asynchronously compacts built terrain BLASes without stalling the CPU. After a frame records BLAS builds, this class
 * queries their compacted sizes into a per-batch query pool, polls non-blockingly on subsequent frames, and copies each
 * ready BLAS into a right-sized {@link AccelerationStructure}.
 */
final class BlasCompactor implements AutoCloseable {
    private static final int LONGS_PER_QUERY_RESULT = 2;
    private static final long QUERY_RESULT_STRIDE_BYTES = LONGS_PER_QUERY_RESULT * Long.BYTES;

    record Entry(SectionMesh mesh, SectionBlas original) {
    }

    private record Batch(long queryPool, List<Entry> entries) {
    }

    private final SunflowerVulkanContext ctx;
    private final Deque<Batch> pending = new ArrayDeque<>();

    BlasCompactor(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    /**
     * Records compacted-size queries for newly built BLASes. The caller must place a memory barrier between the BLAS
     * build command and this call.
     */
    void enqueue(VkCommandBuffer cb, List<Entry> entries) {
        if (entries.isEmpty()) {
            return;
        }

        long queryPool;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pPool = stack.mallocLong(1);
            var poolInfo = VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(KHRAccelerationStructure.VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR)
                    .queryCount(entries.size());
            this.ctx.check(VK12.vkCreateQueryPool(this.ctx.vkDevice(), poolInfo, null, pPool),
                    "Failed to create BLAS compaction query pool");
            queryPool = pPool.get(0);
        }

        // hostQueryReset is required by RenderPearl's Vulkan 1.2 feature set.
        VK12.vkResetQueryPool(this.ctx.vkDevice(), queryPool, 0, entries.size());

        LongBuffer handles = MemoryUtil.memAllocLong(entries.size());
        try {
            for (int i = 0; i < entries.size(); i++) {
                handles.put(i, entries.get(i).original().structure().handle);
            }

            KHRAccelerationStructure.vkCmdWriteAccelerationStructuresPropertiesKHR(
                    cb, handles, KHRAccelerationStructure.VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR,
                    queryPool, 0);
        } finally {
            MemoryUtil.memFree(handles);
        }

        this.pending.addLast(new Batch(queryPool, entries));
    }

    /**
     * Polls completed query batches without waiting and records compacting copies for every BLAS still alive in
     * {@code built}. Replaced originals are queued for deferred destruction.
     */
    void compactReady(VkCommandBuffer cb, Map<SectionMesh, List<SectionBlas>> built) {
        while (!this.pending.isEmpty()) {
            Batch batch = this.pending.peekFirst();
            int count = batch.entries.size();
            LongBuffer results = MemoryUtil.memAllocLong(count * LONGS_PER_QUERY_RESULT);

            try {
                int status = VK12.vkGetQueryPoolResults(
                        this.ctx.vkDevice(), batch.queryPool, 0, count, results, QUERY_RESULT_STRIDE_BYTES,
                        VK12.VK_QUERY_RESULT_64_BIT | VK12.VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
                if (status == VK12.VK_NOT_READY) {
                    return;
                }
                this.ctx.check(status, "Failed to read BLAS compaction query results");

                for (int i = 0; i < count; i++) {
                    if (results.get(i * LONGS_PER_QUERY_RESULT + 1) == 0) {
                        return;
                    }
                }

                this.pending.removeFirst();
                this.recordCompactions(cb, batch, results, built);
            } finally {
                MemoryUtil.memFree(results);
            }

            long finishedPool = batch.queryPool;
            this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), finishedPool, null));
        }
    }

    private void recordCompactions(VkCommandBuffer cb, Batch batch, LongBuffer results,
                                   Map<SectionMesh, List<SectionBlas>> built) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var copyInfo = VkCopyAccelerationStructureInfoKHR.calloc(stack).sType$Default()
                    .mode(KHRAccelerationStructure.VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR);

            for (int i = 0; i < batch.entries.size(); i++) {
                Entry entry = batch.entries.get(i);
                List<SectionBlas> section = built.get(entry.mesh());
                if (section == null) {
                    continue;
                }

                int index = section.indexOf(entry.original());
                if (index < 0) {
                    continue;
                }

                long compactedSizeBytes = results.get(i * LONGS_PER_QUERY_RESULT);
                if (compactedSizeBytes <= 0 || compactedSizeBytes >= entry.original().structure().sizeBytes) {
                    section.set(index, entry.original().withCompacted(entry.original().structure()));
                    continue;
                }

                var compacted = new AccelerationStructure(this.ctx, "section BLAS (compacted)",
                        KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, compactedSizeBytes);
                copyInfo.src(entry.original().structure().handle).dst(compacted.handle);
                KHRAccelerationStructure.vkCmdCopyAccelerationStructureKHR(cb, copyInfo);

                section.set(index, entry.original().withCompacted(compacted));
                entry.original().structure().close();
            }
        }
    }

    int pendingCount() {
        int count = 0;
        for (Batch batch : this.pending) {
            count += batch.entries.size();
        }
        return count;
    }

    void clear() {
        for (Batch batch : this.pending) {
            long pool = batch.queryPool;
            this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), pool, null));
        }
        this.pending.clear();
    }

    @Override
    public void close() {
        this.clear();
    }
}
