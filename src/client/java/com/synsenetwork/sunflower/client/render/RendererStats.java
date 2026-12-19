package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.render.lighting.FrameDenoisers;
import com.synsenetwork.sunflower.client.render.warp.FrameWarp;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.vulkan.VramStats;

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
        FramePresenter.Stats generation) {

    private static final double BYTES_PER_MB = 1024.0 * 1024.0;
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

    public List<String> formatDebugLines() {
        String vramLine = this.formatVramLine();
        if (!this.enabled) {
            return List.of("", vramLine, "Sunflower: Off");
        }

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
                "Scratch: %.1f | Idx: %.1f | Mat: %.1f MB",
                scratchTotalBytes / BYTES_PER_MB,
                this.blas.indexBytes() / BYTES_PER_MB,
                this.blas.materialBytes() / BYTES_PER_MB);

        String lightsLine = String.format(Locale.ROOT,
                "Lights: %d | %.1f | Rsv: %.1f MB",
                this.lights.emitterCount(),
                this.lights.bufferBytes() / BYTES_PER_MB,
                this.reservoirBytes / BYTES_PER_MB);

        String imagesLine = String.format(Locale.ROOT,
                "RT: %.1f | Cache: %.1f MB",
                (this.targetBytes + this.uniformBytes) / BYTES_PER_MB,
                this.radianceCacheBytes / BYTES_PER_MB);

        var lines = new ArrayList<>(List.of("", vramLine, sunflowerLine, blasLine, dynamicLine, tlasLine, buffersLine,
                lightsLine, imagesLine));
        if (!this.denoiser.isAvailable()) {
            lines.add("NRD: missing, see the log");
        } else if (this.denoiser.bytes() > 0) {
            lines.add("NRD: " + this.formatMb(this.denoiser.bytes()));
        }
        if (this.warp.enabled()) {
            lines.add(this.warp.active()
                    ? String.format(Locale.ROOT, "Warp: ON (+%d%%) | wait %.1f ms | lead %.1f° -> Δ %.1f°",
                            this.warp.overscanPercent(), this.warp.waitMs(), this.warp.leadDegrees(),
                            this.warp.turnDegrees())
                    : "Warp: idle");
        }
        if (this.generation.enabled()) {
            lines.add(String.format(Locale.ROOT,
                    "Generation: %.0f presents/s | midpoint %.2f ms (peak %.2f) | %d late/s",
                    this.generation.shownPerSecond(), this.generation.offPaceMs(), this.generation.peakMs(),
                    this.generation.lateFrames()));
        }
        return lines;
    }

    private String formatVramLine() {
        if (this.vram.osBudget()) {
            return String.format(Locale.ROOT, "VRAM: %d / %d MB (VMA %d MB)",
                    Math.round(this.vram.usageBytes() / BYTES_PER_MB),
                    Math.round(this.vram.budgetBytes() / BYTES_PER_MB),
                    Math.round(this.vram.vmaAllocatedBytes() / BYTES_PER_MB));
        }

        return String.format(Locale.ROOT, "VRAM: VMA %d / %d MB",
                Math.round(this.vram.vmaAllocatedBytes() / BYTES_PER_MB),
                Math.round(this.vram.totalBytes() / BYTES_PER_MB));
    }

    private String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / BYTES_PER_MB);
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
