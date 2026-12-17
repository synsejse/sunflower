package com.synsenetwork.sunflower.client.render.lighting;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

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
    private static final int SLOTS = BUCKETS * 8;
    /** A tag, an entry, and how much of it is the sun's. */
    private static final int ENTRY_BYTES_PER_SLOT = 4 + 16 + 4;
    /** The tag of a new cell, how many samples it got, and their sums. */
    private static final int SAMPLE_BYTES_PER_SLOT = 4 + 4 + 28;

    /** The resolve shader takes a bucket per thread, in rows of so many. */
    private static final int BUCKETS_PER_ROW = 256;

    private final SunflowerVulkanContext ctx;
    /** Never change within a frame once {@link #update} is done. */
    private final SunflowerBuffer entries;
    private final SunflowerBuffer samples;
    /** Whether the previous frame kept the cells up to date. After a gap they can't tell how old they are. */
    private boolean isCurrent;
    private boolean closed;

    public RadianceCache(SunflowerVulkanContext ctx) {
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        this.ctx = ctx;
        this.entries = SunflowerBuffer.deviceLocal(
                ctx, "radiance cache entries", (long) SLOTS * ENTRY_BYTES_PER_SLOT, usage);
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
    }

    /**
     * Makes what the last frame has found available to this one. Passes that don't use the cache may run at the same
     * time; all others need a barrier before them.
     */
    public void update(VkCommandBuffer cb, int frame, ComputePipeline resolve, boolean isUsed) {
        if (!isUsed) {
            this.isCurrent = false;
            return;
        }

        if (!this.isCurrent) {
            VK12.vkCmdFillBuffer(cb, this.entries.handle, 0, VK12.VK_WHOLE_SIZE, 0);
            VK12.vkCmdFillBuffer(cb, this.samples.handle, 0, VK12.VK_WHOLE_SIZE, 0);
            this.ctx.barriers.clearToCompute(cb);
            this.isCurrent = true;
        }

        resolve.descriptors.buffer(0, this.entries);
        resolve.descriptors.buffer(1, this.samples);
        resolve.dispatch(cb, frame, BUCKETS_PER_ROW, BUCKETS / BUCKETS_PER_ROW);
        this.ctx.profiler.mark(cb, RESOLVE_SHADER);
    }

    public long sizeBytes() {
        return this.entries.sizeBytes + this.samples.sizeBytes;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.entries.close();
        this.samples.close();
    }
}
