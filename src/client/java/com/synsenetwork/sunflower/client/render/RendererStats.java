package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.render.lighting.FrameDenoisers;
import com.synsenetwork.sunflower.client.render.warp.FrameWarp;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.vulkan.VramStats;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Snapshot of GPU VRAM and Sunflower acceleration-structure / buffer memory for the F3 debug overlay. */
public record RendererStats(
        VramStats vram,
        boolean enabled,
        SectionBlasManager.Stats blas,
        WavingFoliage.Stats foliage,
        DynamicScene.Stats dynamic,
        TlasBuilder.Stats tlas,
        LightGrid.Stats lights,
        long targetBytes,
        long reservoirBytes,
        long radianceCacheBytes,
        FrameDenoisers.Stats denoiser,
        long uniformBytes,
        FrameWarp.Stats warp,
        FramePresenter.Stats generation,
        @Nullable FrameStatus frame,
        List<String> timings,
        String occupancy) {

    private static final double BYTES_PER_MIB = 1024.0 * 1024.0;
    private static final double TRIS_PER_MILLION = 1_000_000.0;
    private static final double TRIS_PER_THOUSAND = 1_000.0;

    public long totalSunflowerBytes() {
        return this.blas.blasBytes()
                + this.blas.scratchBytes()
                + this.blas.indexBytes()
                + this.blas.materialBytes()
                + this.foliage.bytes()
                + this.dynamic.totalBytes()
                + this.tlas.structureBytes()
                + this.tlas.instanceBufferBytes()
                + this.tlas.recordBufferBytes()
                + this.tlas.scratchBytes()
                + this.lights.bufferBytes()
                + this.targetBytes
                + this.reservoirBytes
                + this.radianceCacheBytes
                + this.denoiser.bytes()
                + this.uniformBytes;
    }

    public List<String> formatDebugLines(SunflowerConfig config) {
        if (!this.enabled) {
            return List.of("", "Sunflower · Off");
        }

        var lines = new ArrayList<String>();
        if (config.debugOverview) {
            lines.add("");
            lines.add("Sunflower · Vulkan RT");
            if (this.frame != null) {
                lines.add(this.frame.resolution() + " · " + this.frame.processing());
                lines.add(this.frame.rate());
                if (this.frame.generator() != null) {
                    lines.add(String.format(Locale.ROOT, "%s · %.0f presents/s",
                            this.frame.generator().getDisplayName().getString(), this.generation.shownPerSecond()));
                    lines.add(String.format(Locale.ROOT, "Midpoint %.2f ms · peak %.2f · %d late/s",
                            this.generation.offPaceMs(), this.generation.peakMs(), this.generation.lateFrames()));
                } else if (config.frameGeneration) {
                    lines.add("Frame generation inactive");
                }
            }
            if (this.warp.enabled()) {
                lines.add(this.warp.active()
                        ? String.format(Locale.ROOT, "Warp +%d%% · wait %.1f ms · %.1f° → %.1f°",
                                this.warp.overscanPercent(), this.warp.waitMs(), this.warp.leadDegrees(),
                                this.warp.turnDegrees())
                        : "Warp idle");
            }
            lines.add(this.formatVramLine());
            if (!this.denoiser.isAvailable()) {
                lines.add("NRD unavailable");
            }
        }
        if (config.debugPerformance) {
            lines.add("");
            lines.addAll(this.timings.isEmpty() ? List.of("Sampling GPU timings…") : this.timings);
        }
        if (config.debugMemory) {
            this.appendMemory(lines);
        }
        return lines;
    }

    private void appendMemory(List<String> lines) {
        long tlasTotalBytes = this.tlas.structureBytes()
                + this.tlas.instanceBufferBytes()
                + this.tlas.recordBufferBytes();
        long scratchTotalBytes = this.blas.scratchBytes() + this.tlas.scratchBytes();
        long savedBytes = Math.max(0, this.blas.uncompactedBytes() - this.blas.blasBytes());
        int compactPercent = this.blas.blasCount() == 0 || this.blas.compactedCount() == this.blas.blasCount()
                ? 100
                : Math.min(99, (int) (100L * this.blas.compactedCount() / this.blas.blasCount()));

        String sunflowerLine = String.format(Locale.ROOT,
                "Sunflower: %s (%s tris)",
                this.formatMb(this.totalSunflowerBytes()),
                this.formatCount(this.blas.triangleCount() + this.dynamic.triangleCount()));

        String blasLine = this.blas.pendingCompactCount() > 0
                ? String.format(Locale.ROOT, "BLAS: %s (%d, %d%%, -%s)",
                        this.formatMb(this.blas.blasBytes()), this.blas.blasCount(),
                        compactPercent, this.formatMb(savedBytes))
                : String.format(Locale.ROOT, "BLAS: %s (%d, -%s)",
                        this.formatMb(this.blas.blasBytes()), this.blas.blasCount(),
                        this.formatMb(savedBytes));

        String dynamicLine = String.format(Locale.ROOT,
                "Dynamic: %s (%d obj, %s tris)",
                this.formatMb(this.dynamic.totalBytes()),
                this.dynamic.objectCount(),
                this.formatCount(this.dynamic.triangleCount()));

        String tlasLine = String.format(Locale.ROOT,
                "TLAS: %s (%d inst)",
                this.formatMb(tlasTotalBytes),
                this.tlas.instanceCount());

        String buffersLine = String.format(Locale.ROOT,
                "Scratch: %.1f | Idx: %.1f | Mat: %.1f MiB",
                scratchTotalBytes / BYTES_PER_MIB,
                this.blas.indexBytes() / BYTES_PER_MIB,
                this.blas.materialBytes() / BYTES_PER_MIB);

        String lightsLine = String.format(Locale.ROOT,
                "Lights: %d | %.1f | Rsv: %.1f MiB",
                this.lights.emitterCount(),
                this.lights.bufferBytes() / BYTES_PER_MIB,
                this.reservoirBytes / BYTES_PER_MIB);

        String imagesLine = String.format(Locale.ROOT,
                "RT: %.1f | Cache: %.1f MiB",
                (this.targetBytes + this.uniformBytes) / BYTES_PER_MIB,
                this.radianceCacheBytes / BYTES_PER_MIB);

        lines.addAll(List.of("", sunflowerLine, blasLine,
                "Pending: " + this.blas.waitingSections() + " sections · " + this.blas.pendingCompactCount() + " compactions",
                dynamicLine, tlasLine, buffersLine, lightsLine, imagesLine));
        if (!this.occupancy.isEmpty()) {
            lines.add("Cache: " + this.occupancy);
        }
        if (!this.denoiser.isAvailable()) {
            lines.add("NRD: missing, see the log");
        } else if (this.denoiser.bytes() > 0) {
            lines.add("NRD: " + this.formatMb(this.denoiser.bytes()));
        }
    }

    private String formatVramLine() {
        if (this.vram.osBudget()) {
            return String.format(Locale.ROOT, "VRAM: %d / %d MiB (VMA %d MiB)",
                    Math.round(this.vram.usageBytes() / BYTES_PER_MIB),
                    Math.round(this.vram.budgetBytes() / BYTES_PER_MIB),
                    Math.round(this.vram.vmaAllocatedBytes() / BYTES_PER_MIB));
        }

        return String.format(Locale.ROOT, "VRAM: VMA %d / %d MiB",
                Math.round(this.vram.vmaAllocatedBytes() / BYTES_PER_MIB),
                Math.round(this.vram.totalBytes() / BYTES_PER_MIB));
    }

    private String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MiB", bytes / BYTES_PER_MIB);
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
