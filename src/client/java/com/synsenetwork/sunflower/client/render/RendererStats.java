package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.render.lighting.FrameDenoisers;
import com.synsenetwork.sunflower.client.render.lighting.RadianceCache;
import com.synsenetwork.sunflower.client.render.warp.FrameWarp;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler;
import com.synsenetwork.sunflower.client.vulkan.VramStats;
import com.synsenetwork.sunflower.client.vulkan.memory.MappedBuffers;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Snapshot for the F3 debug overlay: what the last traced frame was made of, GPU times, the scene, and the memory of
 * Sunflower. A line is a full name and its numbers with their units, as short as vanilla's own lines.
 *
 * @param targetBytes        of all images that the passes write, the upscaler's and the frame generator's included
 * @param radianceCacheBytes of the table alone
 * @param mapped             the buffers that the CPU writes or reads, which the bytes of the others leave out
 */
public record RendererStats(
        VramStats vram,
        boolean enabled,
        SectionBlasManager.Stats blas,
        DistantTerrain.Stats distant,
        WavingFoliage.Stats foliage,
        DynamicScene.Stats dynamic,
        TlasBuilder.Stats tlas,
        LightGrid.Stats lights,
        long targetBytes,
        long reservoirBytes,
        long radianceCacheBytes,
        FrameDenoisers.Stats denoiser,
        MappedBuffers.Stats mapped,
        FrameWarp.Stats warp,
        FramePresenter.Stats generation,
        @Nullable FrameStatus frame,
        GpuProfiler.@Nullable Timings timings,
        RadianceCache.@Nullable Occupancy cacheOccupancy) {

    private static final double BYTES_PER_MIB = 1024.0 * 1024.0;
    private static final double TRIS_PER_MILLION = 1_000_000.0;
    private static final double TRIS_PER_THOUSAND = 1_000.0;

    /** What only the GPU reads and writes: acceleration structures, the space to build them in, images and light. */
    public long gpuOnlyBytes() {
        return this.structureBytes()
                + this.targetBytes
                + this.reservoirBytes
                + this.lights.bufferBytes()
                + this.radianceCacheBytes
                + this.denoiser.bytes();
    }

    public long totalSunflowerBytes() {
        return this.gpuOnlyBytes() + this.mapped.totalBytes();
    }

    /** The sections of F3 that are on in {@code config}, each group of lines after an empty one. */
    public List<String> formatDebugLines(SunflowerConfig config) {
        if (!this.enabled) {
            return List.of("", "Sunflower: Off");
        }

        List<String> lines = new ArrayList<>();
        if (config.debugOverview) {
            this.appendOverview(lines, config);
        }
        if (config.debugPerformance) {
            this.appendTimings(lines);
        }
        if (config.debugMemory) {
            this.appendScene(lines);
            this.appendMemory(lines);
        }
        return lines;
    }

    /** What the frame is made of, as opposed to what the settings ask for. Vanilla's own lines have the FPS. */
    private void appendOverview(List<String> lines, SunflowerConfig config) {
        lines.add("");
        lines.add("Sunflower");

        if (this.frame != null) {
            lines.add("Resolution: " + this.frame.resolution());
        }
        if (this.frame != null && this.frame.view() != DebugView.NONE) {
            lines.add("Debug View: " + this.frame.view().getDisplayName().getString());
        } else if (this.frame != null && this.frame.upscaler() != null) {
            lines.add("Upscaling: " + this.frame.processing());
        } else if (this.frame != null && config.upscaling != UpscalingMode.OFF) {
            lines.add("Upscaling: not running");
        }

        if (this.frame != null && this.frame.generator() != null) {
            lines.add(String.format(Locale.ROOT, "Frame Generation: %s, %.0f fps",
                    this.frame.generator().getDisplayName().getString(), this.generation.shownPerSecond()));
            lines.add(String.format(Locale.ROOT, "Frame Pacing: %.2fms off, %.2fms worst, %d late",
                    this.generation.offPaceMs(), this.generation.peakMs(), this.generation.lateFrames()));
        } else if (this.frame != null && config.frameGeneration) {
            lines.add("Frame Generation: not running");
        }

        if (this.warp.active()) {
            lines.add(String.format(Locale.ROOT, "Frame Warp: %d%% margin, %.1fms wait, %.1f° lead, %.1f° turn",
                    this.warp.overscanPercent(), this.warp.waitMs(), this.warp.leadDegrees(),
                    this.warp.turnDegrees()));
        } else if (this.warp.enabled()) {
            lines.add("Frame Warp: idle");
        }

        lines.add(this.vram.osBudget()
                ? String.format(Locale.ROOT, "VRAM: %dMiB/%dMiB",
                        Math.round(this.vram.usageBytes() / BYTES_PER_MIB),
                        Math.round(this.vram.budgetBytes() / BYTES_PER_MIB))
                : String.format(Locale.ROOT, "VRAM allocated: %dMiB/%dMiB",
                        Math.round(this.vram.vmaAllocatedBytes() / BYTES_PER_MIB),
                        Math.round(this.vram.totalBytes() / BYTES_PER_MIB)));
        if (!this.denoiser.isAvailable()) {
            lines.add("Denoiser: missing");
        }
    }

    private void appendTimings(List<String> lines) {
        lines.add("");
        if (this.timings == null) {
            // Only for the first frames after the setting or the renderer came on.
            lines.add("GPU frame time: measuring");
            return;
        }

        lines.add(String.format(Locale.ROOT, "GPU frame time: %.2fms", this.timings.totalMs()));
        this.timings.sectionMs().forEach((section, ms) ->
                lines.add(String.format(Locale.ROOT, "%s: %.2fms", section.label(), ms)));
        lines.add(String.format(Locale.ROOT, "GPU upload rate: %.2fMiB/s", this.timings.uploadMibPerSecond()));
    }

    private void appendScene(List<String> lines) {
        lines.add("");
        long triangles = this.blas.triangleCount() + this.distant.triangleCount() + this.dynamic.triangleCount();
        lines.add(String.format(Locale.ROOT, "Scene: %s triangles, %d meshes, %d lights",
                this.formatCount(triangles), this.tlas.instanceCount(), this.lights.emitterCount()));
        lines.add(String.format(Locale.ROOT, "Terrain: %d meshes, %d building, %d compacting",
                this.blas.blasCount(), this.blas.waitingSections(), this.blas.pendingCompactCount()));
        if (this.distant.meshCount() > 0) {
            lines.add(String.format(Locale.ROOT, "Distant terrain: %d meshes, %s triangles",
                    this.distant.meshCount(), this.formatCount(this.distant.triangleCount())));
        }
        lines.add(String.format(Locale.ROOT, "Entities: %d, %s triangles",
                this.dynamic.objectCount(), this.formatCount(this.dynamic.triangleCount())));
        lines.add(String.format(Locale.ROOT, "Waving foliage: %d sections, %s triangles",
                this.foliage.sectionCount(), this.formatCount(this.foliage.triangleCount())));
    }

    /** Sunflower's share of the VRAM, and after it the buffers that the driver may also keep in system memory. */
    private void appendMemory(List<String> lines) {
        String cacheUse = "";
        if (this.cacheOccupancy != null) {
            // A cell whose bucket is full has no place, and the light there stays unknown.
            cacheUse = this.cacheOccupancy.fullBucketsPercent() > 0
                    ? String.format(Locale.ROOT, " (%.1f%% used, %.2f%% overflow)",
                            this.cacheOccupancy.takenPercent(), this.cacheOccupancy.fullBucketsPercent())
                    : String.format(Locale.ROOT, " (%.1f%% used)", this.cacheOccupancy.takenPercent());
        }
        String mappedPlace = this.mapped.systemBytes() == 0
                ? "in VRAM"
                : this.formatMib(this.mapped.videoBytes()) + " in VRAM";

        lines.add("");
        lines.add("Sunflower VRAM: " + this.formatMib(this.gpuOnlyBytes() + this.mapped.videoBytes()));
        lines.add("Ray tracing structures: " + this.formatMib(this.structureBytes()));
        lines.add("Frame images: " + this.formatMib(this.targetBytes));
        if (this.denoiser.bytes() > 0) {
            lines.add("Denoiser: " + this.formatMib(this.denoiser.bytes()));
        }
        lines.add("Light reservoirs: " + this.formatMib(this.reservoirBytes));
        lines.add("Light cache: " + this.formatMib(this.radianceCacheBytes) + cacheUse);
        lines.add("CPU-written buffers: " + this.formatMib(this.mapped.totalBytes()) + " (" + mappedPlace + ")");
    }

    /** Of the terrain, the entities, the foliage and the scene over them, with the space they are built in. */
    private long structureBytes() {
        return this.blas.blasBytes()
                + this.blas.scratchBytes()
                + this.distant.bytes()
                + this.foliage.bytes()
                + this.dynamic.structureBytes()
                + this.dynamic.scratchBytes()
                + this.tlas.structureBytes()
                + this.tlas.scratchBytes();
    }

    private String formatMib(long bytes) {
        return String.format(Locale.ROOT, "%.1fMiB", bytes / BYTES_PER_MIB);
    }

    private String formatCount(long count) {
        if (count >= 1_000_000) {
            return String.format(Locale.ROOT, "%.2fM", count / TRIS_PER_MILLION);
        }
        if (count >= 1_000) {
            return String.format(Locale.ROOT, "%.1fk", count / TRIS_PER_THOUSAND);
        }
        return Long.toString(count);
    }
}
