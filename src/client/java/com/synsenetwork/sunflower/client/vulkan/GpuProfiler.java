package com.synsenetwork.sunflower.client.vulkan;

import com.synsenetwork.sunflower.Sunflower;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Logs how long the GPU takes for each part of a frame, averaged over many frames. Only with
 * {@code -Psunflower.profile}; otherwise every method returns at once.
 */
public final class GpuProfiler implements AutoCloseable {
    private static final boolean ENABLED = Boolean.getBoolean("sunflower.profile");
    private static final int MAX_MARKS = 64;
    private static final int FRAMES_PER_REPORT = 120;
    private static final double NS_PER_MS = 1_000_000;

    private final SunflowerVulkanContext ctx;
    private final double nsPerTick;
    private final long[] pools = new long[ENABLED ? SunflowerVulkanContext.FRAMES_IN_FLIGHT : 0];
    /** By frame in flight: what ends at each timestamp but the first. */
    private final List<List<String>> marks = new ArrayList<>();
    private final Map<String, Double> totalMs = new LinkedHashMap<>();
    private int frame;
    private int measuredFrames;
    private final Map<String, Long> counters = new LinkedHashMap<>();

    public void count(String name, long amount) {
        if (ENABLED) {
            this.counters.merge(name, amount, Long::sum);
        }
    }

    /** VMA placement can differ for two allocations with the same usage. */
    public void allocation(String label, int type, long bytes, boolean mapped) {
        if (ENABLED) {
            this.count(label + " bytes (type " + type + (mapped ? ", mapped)" : ")"), bytes);
        }
    }

    GpuProfiler(SunflowerVulkanContext ctx, double nsPerTick) {
        this.ctx = ctx;
        this.nsPerTick = nsPerTick;

        for (int i = 0; i < this.pools.length; i++) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer pPool = stack.mallocLong(1);
                ctx.check(VK12.vkCreateQueryPool(ctx.vkDevice(),
                        VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                                .queryType(VK12.VK_QUERY_TYPE_TIMESTAMP)
                                .queryCount(MAX_MARKS), null, pPool), "Failed to create timestamp queries");
                this.pools[i] = pPool.get(0);
                this.marks.add(new ArrayList<>());
            }
        }
    }

    public boolean isEnabled() {
        return ENABLED;
    }

    /** Starts a frame's measurements, and collects those this frame in flight took the last time. */
    public void begin(VkCommandBuffer cb, int frame) {
        if (!ENABLED) {
            return;
        }

        this.frame = frame;
        this.collect();
        this.marks.get(frame).clear();
        VK12.vkCmdResetQueryPool(cb, this.pools[frame], 0, MAX_MARKS);
        VK12.vkCmdWriteTimestamp(cb, VK12.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.pools[frame], 0);
    }

    /** Ends what was recorded since the previous mark. Parts of the same name are added up. */
    public void mark(VkCommandBuffer cb, String name) {
        if (!ENABLED || this.marks.get(this.frame).size() >= MAX_MARKS - 1) {
            return;
        }

        this.marks.get(this.frame).add(name);
        VK12.vkCmdWriteTimestamp(cb, VK12.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.pools[this.frame],
                this.marks.get(this.frame).size());
    }

    private void collect() {
        List<String> names = this.marks.get(this.frame);
        if (names.isEmpty()) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer ticks = stack.mallocLong(names.size() + 1);
            int result = VK12.vkGetQueryPoolResults(this.ctx.vkDevice(), this.pools[this.frame], 0, names.size() + 1,
                    ticks, Long.BYTES, VK12.VK_QUERY_RESULT_64_BIT);
            if (result != VK12.VK_SUCCESS) {
                return;
            }

            for (int i = 0; i < names.size(); i++) {
                double ms = (ticks.get(i + 1) - ticks.get(i)) * this.nsPerTick / NS_PER_MS;
                this.totalMs.merge(names.get(i), ms, Double::sum);
            }
        }

        this.measuredFrames++;
        if (this.measuredFrames < FRAMES_PER_REPORT) {
            return;
        }

        double sumMs = this.totalMs.values().stream().mapToDouble(ms -> ms).sum();
        Sunflower.LOGGER.info("GPU {} ms: {}", this.format(sumMs), this.totalMs.entrySet().stream()
                .map(entry -> entry.getKey() + " " + this.format(entry.getValue()))
                .collect(Collectors.joining(", ")));
        Sunflower.LOGGER.info("Sunflower totals over {} frames {}", this.measuredFrames, this.counters);
        this.counters.clear();
        this.totalMs.clear();
        this.measuredFrames = 0;
    }

    private String format(double totalMs) {
        return String.format(Locale.ROOT, "%.3f", totalMs / this.measuredFrames);
    }

    @Override
    public void close() {
        for (long pool : this.pools) {
            this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), pool, null));
        }
    }
}
