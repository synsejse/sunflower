package com.synsenetwork.sunflower.client.vulkan;

import com.synsenetwork.sunflower.Sunflower;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Measures how long the GPU takes for each part of a frame, without ever waiting for it. F3 gets the parts added up by
 * {@link Section} and averaged over a few frames, for as long as its setting is on. With {@code -Psunflower.profile},
 * the log gets every part by name and the counters, averaged over many frames.
 */
public final class GpuProfiler implements AutoCloseable {
    /** What F3 adds the parts of a frame up to. */
    public enum Section {
        GEOMETRY("Geometry"),
        LIGHTING("Lighting"),
        DENOISING("Denoising"),
        UPSCALING("Upscaling"),
        POST("Post-processing"),
        GENERATION("Frame generation"),
        /** Time in which the GPU has nothing of ours to do: vanilla's draws, and the wait for a late latch. */
        GAPS("Vanilla + idle");

        private final String label;

        Section(String label) {
            this.label = label;
        }

        public String label() {
            return this.label;
        }
    }

    /**
     * For F3.
     *
     * @param frames               how many frames the times are the average of
     * @param sectionMs            the sections that took any time, in the order they first ran
     * @param uploadMibPerSecond   what {@link #upload} was told of lately
     */
    public record Timings(int frames, Map<Section, Double> sectionMs, double uploadMibPerSecond) {
        public double totalMs() {
            return this.sectionMs.values().stream().mapToDouble(Double::doubleValue).sum();
        }
    }

    private record Mark(Section section, String name) {
    }

    private static final boolean LOGGING = Boolean.getBoolean("sunflower.profile");
    private static final int MAX_MARKS = 64;
    private static final int FRAMES_PER_REPORT = 120;
    /** Short enough for F3 to follow a change, long enough to read. */
    private static final int FRAMES_PER_SAMPLE = 16;
    private static final long UPLOAD_INTERVAL_NS = 500_000_000L;
    private static final double NS_PER_MS = 1_000_000;
    private static final double NS_PER_SECOND = 1_000_000_000;
    private static final double BYTES_PER_MIB = 1024 * 1024;

    private final SunflowerVulkanContext ctx;
    private final double nsPerTick;
    /** {@code VK_NULL_HANDLE} until something is measured. */
    private final long[] pools = new long[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    /** By frame in flight: what ends at each timestamp but the first. */
    private final List<List<Mark>> marks = new ArrayList<>();
    private int frame;

    // For the log.
    private final Map<String, Double> totalMs = new LinkedHashMap<>();
    private final Map<String, Long> counters = new LinkedHashMap<>();
    private int measuredFrames;

    // For F3.
    private final Map<Section, Double> sampledMs = new EnumMap<>(Section.class);
    private boolean sampling;
    private int sampledFrames;
    private long uploadedBytes;
    private long uploadStartNs;
    private double uploadMibPerSecond;
    private @Nullable Timings timings;
    private boolean closed;

    GpuProfiler(SunflowerVulkanContext ctx, double nsPerTick) {
        this.ctx = ctx;
        this.nsPerTick = nsPerTick;
        for (int i = 0; i < this.pools.length; i++) {
            this.marks.add(new ArrayList<>());
        }
    }

    public boolean isLogging() {
        return LOGGING;
    }

    /** The last finished sample, {@code null} if there is none yet or F3's timings are off. */
    public @Nullable Timings timings() {
        return this.timings;
    }

    /** Adds to a total that the log reports. */
    public void count(String name, long amount) {
        if (LOGGING) {
            this.counters.merge(name, amount, Long::sum);
        }
    }

    /** Counts bytes that the CPU has written for the GPU this frame, which F3 shows as a rate. */
    public void upload(String name, long bytes) {
        this.uploadedBytes += bytes;
        this.count(name, bytes);
    }

    /** Counts an allocation by where VMA has put it, which can differ for two of the same usage. */
    public void allocation(String label, int memoryType, long bytes, boolean mapped) {
        if (LOGGING) {
            this.count(label + " bytes (type " + memoryType + (mapped ? ", mapped)" : ")"), bytes);
        }
    }

    /**
     * Starts a frame's measurements, and collects those this frame in flight took the last time.
     *
     * @param samples whether F3 wants the times, which the log gets either way
     */
    public void begin(VkCommandBuffer cb, int frame, boolean samples) {
        if (samples != this.sampling) {
            this.sampling = samples;
            this.restartSampling();
        }
        if (!this.isMeasuring()) {
            return;
        }

        if (this.pools[frame] == VK12.VK_NULL_HANDLE) {
            this.createPools();
        }
        this.frame = frame;
        this.collect();
        this.marks.get(frame).clear();
        VK12.vkCmdResetQueryPool(cb, this.pools[frame], 0, MAX_MARKS);
        VK12.vkCmdWriteTimestamp(cb, VK12.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.pools[frame], 0);
    }

    /**
     * Ends what was recorded since the previous mark. Parts of the same name are added up. Also without measurements,
     * the crash report after a hang names the last part that the GPU has finished.
     */
    public void mark(VkCommandBuffer cb, Section section, String name) {
        this.ctx.checkpoint(cb, name);

        List<Mark> frameMarks = this.marks.get(this.frame);
        if (!this.isMeasuring() || frameMarks.size() >= MAX_MARKS - 1) {
            return;
        }

        frameMarks.add(new Mark(section, name));
        VK12.vkCmdWriteTimestamp(cb, VK12.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.pools[this.frame],
                frameMarks.size());
    }

    private boolean isMeasuring() {
        return LOGGING || this.sampling;
    }

    private void restartSampling() {
        this.timings = null;
        this.sampledMs.clear();
        this.sampledFrames = 0;
        this.uploadedBytes = 0;
        this.uploadStartNs = System.nanoTime();
        this.uploadMibPerSecond = 0;

        if (!LOGGING) {
            // Whatever is still in flight was marked for the other state.
            this.marks.forEach(List::clear);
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
            }
        }
    }

    private void collect() {
        List<Mark> frameMarks = this.marks.get(this.frame);
        if (frameMarks.isEmpty()) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer ticks = stack.mallocLong(frameMarks.size() + 1);
            int result = VK12.vkGetQueryPoolResults(this.ctx.vkDevice(), this.pools[this.frame], 0,
                    frameMarks.size() + 1, ticks, Long.BYTES, VK12.VK_QUERY_RESULT_64_BIT);
            if (result != VK12.VK_SUCCESS) {
                return;
            }

            for (int i = 0; i < frameMarks.size(); i++) {
                Mark mark = frameMarks.get(i);
                double ms = (ticks.get(i + 1) - ticks.get(i)) * this.nsPerTick / NS_PER_MS;
                if (LOGGING) {
                    this.totalMs.merge(mark.name, ms, Double::sum);
                }
                if (this.sampling) {
                    this.sampledMs.merge(mark.section, ms, Double::sum);
                }
            }
        }

        if (this.sampling) {
            this.sample();
        }
        if (LOGGING) {
            this.report();
        }
    }

    private void sample() {
        long now = System.nanoTime();
        if (now - this.uploadStartNs >= UPLOAD_INTERVAL_NS) {
            double seconds = (now - this.uploadStartNs) / NS_PER_SECOND;
            this.uploadMibPerSecond = this.uploadedBytes / BYTES_PER_MIB / seconds;
            this.uploadStartNs = now;
            this.uploadedBytes = 0;
        }

        this.sampledFrames++;
        if (this.sampledFrames < FRAMES_PER_SAMPLE) {
            return;
        }

        Map<GpuProfiler.Section, Double> sectionMs = new EnumMap<>(Section.class);
        this.sampledMs.forEach((section, ms) -> sectionMs.put(section, ms / this.sampledFrames));
        this.timings = new Timings(this.sampledFrames, sectionMs, this.uploadMibPerSecond);
        this.sampledMs.clear();
        this.sampledFrames = 0;
    }

    private void report() {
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
            if (pool != VK12.VK_NULL_HANDLE) {
                this.ctx.queueForDestroy(() -> VK12.vkDestroyQueryPool(this.ctx.vkDevice(), pool, null));
            }
        }
    }
}
