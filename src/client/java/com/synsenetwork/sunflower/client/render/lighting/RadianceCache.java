package com.synsenetwork.sunflower.client.render.lighting;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.LongBuffer;
import java.util.Locale;

/**
 * The light on the surfaces around the camera, in a hash table of small cells of the world that outlives frames, so
 * that rays of the GI passes can look up what they hit. {@code radiance_cache_update_pass.slang} finds that light, and
 * {@code translucent_light_pass.slang} that of water and glass. {@code radiance_cache_resolve_pass.slang} averages it
 * at the end of a frame, for all passes of the next one. The shaders are NVIDIA's SHaRC, see
 * {@code radiance_cache.slang}.
 */
public final class RadianceCache implements AutoCloseable {
    public static final String RESOLVE_SHADER = "lighting/radiance_cache/radiance_cache_resolve_pass";

    /** Mirrored in radiance_cache.slang. */
    private static final int CELLS = 1 << 20;
    /** {@code SharcAccumulationData} in SHaRC's {@code SharcTypes.h} */
    private static final int SUM_BYTES = 16;
    /** {@code SharcPackedData} there */
    private static final int CELL_BYTES = 16;

    /** One cell per thread, mirrored in radiance_cache_resolve_pass.slang. */
    private static final int CELLS_PER_ROW = 1024;
    private static final int FRAMES_PER_CENSUS = 240;
    /** After so many frames a copy of the keys has left the GPU, whatever is in flight. */
    private static final int FRAMES_UNTIL_COPIED = 16;

    private final SunflowerVulkanContext ctx;
    /** Which place each cell is for, 0 for a free one. */
    private final SunflowerBuffer keys;
    /** What this frame's paths have found so far. */
    private final SunflowerBuffer sums;
    /** Only change in {@link #resolve}, so all passes before it find the same. */
    private final SunflowerBuffer cells;
    /**
     * The keys as they were at the last census, to count how full the table is. {@code null} unless
     * {@link #countOccupancy} wants it.
     */
    private @Nullable SunflowerBuffer keyCopy;
    private @Nullable Double takenPercent;
    private int framesSinceCensus;
    /** Whether the GPU still copies the keys, or has copied them and nobody has counted them yet. */
    private boolean awaitsCount;
    /** Whether the buffers hold anything that this world's light can go on from. */
    private boolean isCurrent;
    private boolean closed;

    public RadianceCache(SunflowerVulkanContext ctx) {
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        this.ctx = ctx;
        this.keys = SunflowerBuffer.deviceLocal(ctx, "radiance cache keys", (long) CELLS * Long.BYTES,
                usage | VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        this.sums = SunflowerBuffer.deviceLocal(ctx, "radiance cache sums", (long) CELLS * SUM_BYTES, usage);
        this.cells = SunflowerBuffer.deviceLocal(ctx, "radiance cache cells", (long) CELLS * CELL_BYTES, usage);
    }

    public SunflowerBuffer keys() {
        return this.keys;
    }

    public SunflowerBuffer sums() {
        return this.sums;
    }

    public SunflowerBuffer cells() {
        return this.cells;
    }

    /** Forgets all light before the next frame, as in another world the same places look different. */
    public void reset() {
        this.isCurrent = false;
        this.awaitsCount = false;
        this.takenPercent = null;
        this.framesSinceCensus = FRAMES_PER_CENSUS;
    }

    /** How full the table was at the last census. {@code null} before the first one, and without any. */
    public @Nullable Double takenPercent() {
        return this.takenPercent;
    }

    /**
     * Whether to count from now on how full the table is, which takes a copy of the keys every few seconds. The log of
     * {@code -Psunflower.profile} gets the count either way.
     */
    public void countOccupancy(boolean wanted) {
        boolean counts = wanted || this.ctx.profiler.isLogging();
        if (counts == (this.keyCopy != null)) {
            return;
        }

        if (counts) {
            this.keyCopy = SunflowerBuffer.hostReadable(this.ctx, "radiance cache census", this.keys.sizeBytes,
                    VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            this.framesSinceCensus = FRAMES_PER_CENSUS;
            return;
        }

        this.keyCopy.close();
        this.keyCopy = null;
        this.awaitsCount = false;
        this.takenPercent = null;
    }

    /** Empties the table after a {@link #reset}. Has to come before all passes that use it. */
    public void clearIfReset(VkCommandBuffer cb) {
        if (this.isCurrent) {
            return;
        }

        VK12.vkCmdFillBuffer(cb, this.keys.handle, 0, VK12.VK_WHOLE_SIZE, 0);
        VK12.vkCmdFillBuffer(cb, this.sums.handle, 0, VK12.VK_WHOLE_SIZE, 0);
        VK12.vkCmdFillBuffer(cb, this.cells.handle, 0, VK12.VK_WHOLE_SIZE, 0);
        this.ctx.barriers.clearToCompute(cb);
        this.isCurrent = true;
    }

    /**
     * Makes what this frame's paths have found available to the next frame. Needs a barrier before it and one after it.
     */
    public void resolve(VkCommandBuffer cb, int frame, ComputePipeline pipeline) {
        pipeline.dispatch(cb, frame, CELLS_PER_ROW, CELLS / CELLS_PER_ROW);
        this.ctx.profiler.mark(cb, Section.LIGHTING, RESOLVE_SHADER);

        if (this.keyCopy == null) {
            return;
        }

        this.framesSinceCensus++;
        if (this.awaitsCount && this.framesSinceCensus >= FRAMES_UNTIL_COPIED) {
            this.countKeys();
        }
        if (this.framesSinceCensus >= FRAMES_PER_CENSUS) {
            this.copyKeys(cb);
        }
    }

    /** Starts a census. The keys are counted on the CPU, a few frames later. */
    private void copyKeys(VkCommandBuffer cb) {
        this.ctx.barriers.computeToCopy(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdCopyBuffer(cb, this.keys.handle, this.keyCopy.handle,
                    VkBufferCopy.calloc(1, stack).size(this.keys.sizeBytes));
        }
        this.ctx.barriers.copyToCompute(cb);

        this.framesSinceCensus = 0;
        this.awaitsCount = true;
    }

    private void countKeys() {
        LongBuffer copied = this.keyCopy.mapped().asLongBuffer();
        int taken = 0;
        for (int cell = 0; cell < CELLS; cell++) {
            taken += copied.get(cell) != 0 ? 1 : 0;
        }

        this.takenPercent = 100.0 * taken / CELLS;
        this.awaitsCount = false;
        if (this.ctx.profiler.isLogging()) {
            Sunflower.LOGGER.info(String.format(
                    Locale.ROOT, "Radiance cache: %.1f %% of %d cells taken", this.takenPercent, CELLS));
        }
    }

    /** Of the table. The copy for the census is one of the context's {@code mappedBuffers}. */
    public long sizeBytes() {
        return this.keys.sizeBytes + this.sums.sizeBytes + this.cells.sizeBytes;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.keys.close();
        this.sums.close();
        this.cells.close();
        if (this.keyCopy != null) {
            this.keyCopy.close();
        }
    }
}
