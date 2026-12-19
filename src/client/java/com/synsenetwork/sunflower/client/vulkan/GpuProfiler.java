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
 * Logs how long the GPU takes for each part of a frame, averaged over many frames. F3 timing uses a shorter window and
 * never waits for a query. Command-line profiling keeps its own uninterrupted 120-frame reports.
 */
public final class GpuProfiler implements AutoCloseable {
    private static final boolean LOGGING = Boolean.getBoolean("sunflower.profile");
    private static final long UPLOAD_INTERVAL_NS = 500_000_000L;
    private static final int OVERLAY_FRAMES = 16;
    private static final int MAX_MARKS = 64;
    private static final int FRAMES_PER_REPORT = 120;
    private static final double NS_PER_MS = 1_000_000;

    private final SunflowerVulkanContext ctx;
    private final double nsPerTick;
    private final long[] pools = new long[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    /** By frame in flight: what ends at each timestamp but the first. */
    private final List<List<String>> marks = new ArrayList<>();
    private final Map<String, Double> totalMs = new LinkedHashMap<>();
    private int frame;
    private int measuredFrames;
    private final Map<String, Long> counters = new LinkedHashMap<>();

    private final Map<String, Double> overlayMs = new LinkedHashMap<>();
    private boolean overlay;
    private int overlayFrames;
    private long uploadedBytes;
    private long uploadStart;
    private double uploadRate;
    private List<String> lines = List.of();
    private boolean closed;

    public List<String> lines() {
        return this.lines;
    }

    public void count(String name, long amount) {
        if (this.overlay && (name.equals("dynamic upload bytes") || name.equals("light grid upload bytes"))) {
            this.uploadedBytes += amount;
        }
        if (LOGGING) {
            this.counters.merge(name, amount, Long::sum);
        }
    }

    /** VMA placement can differ for two allocations with the same usage. */
    public void allocation(String label, int type, long bytes, boolean mapped) {
        if (LOGGING) {
            this.count(label + " bytes (type " + type + (mapped ? ", mapped)" : ")"), bytes);
        }
    }

    GpuProfiler(SunflowerVulkanContext ctx, double nsPerTick) {
        this.ctx = ctx;
        this.nsPerTick = nsPerTick;
        if (LOGGING) {
            this.createPools();
        }
    }

    private void createPools() {
        for (int i = 0; i < this.pools.length; i++) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer pPool = stack.mallocLong(1);
                this.ctx.check(VK12.vkCreateQueryPool(this.ctx.vkDevice(),
                        VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                                .queryType(VK12.VK_QUERY_TYPE_TIMESTAMP)
                                .queryCount(MAX_MARKS), null, pPool), "Failed to create timestamp queries");
                this.pools[i] = pPool.get(0);
                this.marks.add(new ArrayList<>());
            }
        }
    }

    public boolean isLogging() {
        return LOGGING;
    }

    /** Starts a frame's measurements, and collects those this frame in flight took the last time. */
    public void begin(VkCommandBuffer cb, int frame, boolean showTimings) {
        if (showTimings != this.overlay) {
            this.overlay = showTimings;
            this.lines = List.of();
            this.overlayFrames = 0;
            this.uploadedBytes = 0;
            this.uploadStart = System.nanoTime();
            this.uploadRate = 0;
            this.overlayMs.clear();
            if (!LOGGING) {
                this.marks.forEach(List::clear);
            }
            if (showTimings && this.marks.isEmpty()) {
                this.createPools();
            }
        }
        if (!LOGGING && !this.overlay) {
            return;
        }

        if (this.overlay) {
            long now = System.nanoTime();
            if (now - this.uploadStart >= UPLOAD_INTERVAL_NS) {
                this.uploadRate = this.uploadedBytes * 1e9 / (now - this.uploadStart) / (1024 * 1024);
                this.uploadStart = now;
                this.uploadedBytes = 0;
            }
        }
        this.frame = frame;
        this.collect();
        this.marks.get(frame).clear();
        VK12.vkCmdResetQueryPool(cb, this.pools[frame], 0, MAX_MARKS);
        VK12.vkCmdWriteTimestamp(cb, VK12.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.pools[frame], 0);
    }

    /** Ends what was recorded since the previous mark. Parts of the same name are added up. */
    public void mark(VkCommandBuffer cb, String name) {
        if ((!LOGGING && !this.overlay) || this.marks.get(this.frame).size() >= MAX_MARKS - 1) {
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
                if (LOGGING) {
                    this.totalMs.merge(names.get(i), ms, Double::sum);
                }
                if (this.overlay) {
                    String group = switch (names.get(i)) {
                        case "terrain", "foliage", "dynamic geometry", "acceleration structures",
                             "gbuffer", "gbuffer_dry" -> "Geometry";
                        case "denoiser", "shadow denoiser" -> "Denoise";
                        case "upscaling" -> "Upscale";
                        case "composite", "eye adaptation", "bloom", "color grading", "temporal anti-aliasing",
                             "frame warp", "selection outline", "hands", "hand copy", "hand overlay" -> "Post";
                        case "frame generation", "generation snapshot", "generation inputs" -> "Generation";
                        case "idle for late latch", "world overlays" -> "Gaps";
                        default -> "Lighting";
                    };
                    this.overlayMs.merge(group, ms, Double::sum);
                }
            }
        }

        if (this.overlay && ++this.overlayFrames == OVERLAY_FRAMES) {
            double total = this.overlayMs.values().stream().mapToDouble(Double::doubleValue).sum();
            var report = new ArrayList<String>();
            report.add(String.format(Locale.ROOT, "GPU span %.2f ms · %d frames", total / OVERLAY_FRAMES, OVERLAY_FRAMES));
            for (var entry : this.overlayMs.entrySet()) {
                report.add(String.format(Locale.ROOT, "%s  %.2f ms", entry.getKey(), entry.getValue() / OVERLAY_FRAMES));
            }
            report.add(String.format(Locale.ROOT, "Mesh + grid  %.2f MiB/s", this.uploadRate));
            this.lines = List.copyOf(report);
            this.overlayFrames = 0;
            this.overlayMs.clear();
        }

        if (!LOGGING) {
            return;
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
        if (this.closed) {
            return;
        }
        this.closed = true;
        for (long pool : this.pools) {
            if (pool == VK12.VK_NULL_HANDLE) {
                continue;
            }
            this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), pool, null));
        }
    }
}
