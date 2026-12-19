package com.synsenetwork.sunflower.client.render.lighting;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.IntBuffer;
import java.util.Locale;

/**
 * The light on the surfaces around the camera, in a hash table of small cells of the world that outlives frames, so
 * that rays of the GI passes can look up what they hit. {@code radiance_cache_update_pass.slang} finds that light, and
 * {@code translucent_light_pass.slang} that of water and glass. {@code radiance_cache_resolve_pass.slang} averages it
 * before the next frame. {@code radiance_cache.slang} has the layout of both buffers.
 */
public final class RadianceCache implements AutoCloseable {
    public static final String RESOLVE_SHADER = "lighting/radiance_cache/radiance_cache_resolve_pass";

    // Mirrored in radiance_cache.slang.
    private static final int BUCKETS = 1 << 16;
    private static final int BUCKET_SLOTS = 8;
    private static final int SLOTS = BUCKETS * BUCKET_SLOTS;
    /** The entries start with the tag of each slot, 0 for a free one. */
    private static final long TAGS_BYTES = (long) SLOTS * Integer.BYTES;
    /** A tag, an entry, and how much of it is the sun's. */
    private static final int ENTRY_BYTES_PER_SLOT = 4 + 16 + 4;
    /** The tag of a new cell, how many samples it got, and their sums. */
    private static final int SAMPLE_BYTES_PER_SLOT = 4 + 4 + 28;

    /** The resolve shader takes a bucket per thread, in rows of so many. */
    private static final int BUCKETS_PER_ROW = 256;
    private static final int FRAMES_PER_CENSUS = 240;

    private final SunflowerVulkanContext ctx;
    /** Never change within a frame once {@link #update} is done. */
    private final SunflowerBuffer entries;
    private final SunflowerBuffer samples;
    /**
     * The tags as they were a census ago, to count how full the table is. A cell whose bucket is full has no place and
     * stays unknown. Only allocated while collecting statistics.
     */
    private SunflowerBuffer tagCopy;
    private String occupancy = "";
    private int framesSinceCensus;
    private boolean hasTagCopy;
    /** Whether the previous frame kept the cells up to date. After a gap they can't tell how old they are. */
    private boolean isCurrent;
    private boolean closed;

    public RadianceCache(SunflowerVulkanContext ctx) {
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        this.ctx = ctx;
        this.entries = SunflowerBuffer.deviceLocal(ctx, "radiance cache entries",
                (long) SLOTS * ENTRY_BYTES_PER_SLOT, usage | VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        this.samples = SunflowerBuffer.deviceLocal(
                ctx, "radiance cache samples", (long) SLOTS * SAMPLE_BYTES_PER_SLOT, usage);
    }

    public SunflowerBuffer entries() {
        return this.entries;
    }

    public SunflowerBuffer samples() {
        return this.samples;
    }

    /** Forgets all light before the next frame, as in another world the same places look different. */
    public void reset() {
        this.isCurrent = false;
        this.hasTagCopy = false;
        this.occupancy = "";
        this.framesSinceCensus = FRAMES_PER_CENSUS;
    }

    public String occupancy() {
        return this.occupancy;
    }

    public void showOccupancy(boolean visible) {
        boolean needed = visible || this.ctx.profiler.isLogging();
        if (needed && this.tagCopy == null) {
            this.tagCopy = SunflowerBuffer.hostReadable(this.ctx, "radiance cache census", TAGS_BYTES,
                    VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            this.framesSinceCensus = FRAMES_PER_CENSUS;
        } else if (!needed && this.tagCopy != null) {
            this.tagCopy.close();
            this.tagCopy = null;
            this.hasTagCopy = false;
            this.occupancy = "";
        }
    }

    /**
     * Makes what the last frame has found available to this one. Passes that don't use the cache may run at the same
     * time; all others need a barrier before them.
     */
    public void update(VkCommandBuffer cb, int frame, ComputePipeline resolve) {
        if (!this.isCurrent) {
            VK12.vkCmdFillBuffer(cb, this.entries.handle, 0, TAGS_BYTES, 0);
            VK12.vkCmdFillBuffer(cb, this.samples.handle, 0, VK12.VK_WHOLE_SIZE, 0);
            this.ctx.barriers.clearToCompute(cb);
            // Zero tags hide stale payloads. There are no samples to resolve or tags to census yet.
            this.isCurrent = true;
            return;
        }

        resolve.descriptors.buffer(0, this.entries);
        resolve.descriptors.buffer(1, this.samples);
        resolve.dispatch(cb, frame, BUCKETS_PER_ROW, BUCKETS / BUCKETS_PER_ROW);
        this.ctx.profiler.mark(cb, RESOLVE_SHADER);

        if (this.tagCopy != null && ++this.framesSinceCensus >= FRAMES_PER_CENSUS) {
            this.framesSinceCensus = 0;
            this.census(cb);
        }
    }

    /** Logs how full the table was at the last census, long since copied, and copies the tags for the next one. */
    private void census(VkCommandBuffer cb) {
        if (this.hasTagCopy) {
            IntBuffer tags = this.tagCopy.mapped().asIntBuffer();
            int taken = 0;
            int fullBuckets = 0;
            for (int bucket = 0; bucket < BUCKETS; bucket++) {
                int takenInBucket = 0;
                for (int slot = 0; slot < BUCKET_SLOTS; slot++) {
                    takenInBucket += tags.get(bucket * BUCKET_SLOTS + slot) != 0 ? 1 : 0;
                }
                taken += takenInBucket;
                fullBuckets += takenInBucket == BUCKET_SLOTS ? 1 : 0;
            }
            this.occupancy = String.format(Locale.ROOT, "%.1f%% used · %.2f%% full buckets",
                    100.0 * taken / SLOTS, 100.0 * fullBuckets / BUCKETS);
            if (this.ctx.profiler.isLogging()) {
                Sunflower.LOGGER.info(String.format(Locale.ROOT,
                        "Radiance cache: %.1f %% of %d cells taken, %.2f %% of %d buckets full",
                        100.0 * taken / SLOTS, SLOTS, 100.0 * fullBuckets / BUCKETS, BUCKETS));
            }
        }

        this.ctx.barriers.computeToCopy(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdCopyBuffer(cb, this.entries.handle, this.tagCopy.handle,
                    VkBufferCopy.calloc(1, stack).size(TAGS_BYTES));
        }
        this.ctx.barriers.copyToCompute(cb);
        this.hasTagCopy = true;
    }

    public long sizeBytes() {
        return this.entries.sizeBytes + this.samples.sizeBytes + (this.tagCopy == null ? 0 : this.tagCopy.sizeBytes);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.entries.close();
        this.samples.close();
        if (this.tagCopy != null) {
            this.tagCopy.close();
        }
    }
}
