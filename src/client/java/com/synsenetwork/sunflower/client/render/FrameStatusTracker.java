package com.synsenetwork.sunflower.client.render;

import org.jspecify.annotations.Nullable;

/** Follows what the traced frames are made of, and how fast they come. Render thread only. */
final class FrameStatusTracker {
    private static final long SAMPLE_INTERVAL_NS = 250_000_000L;
    private static final double NS_PER_MS = 1_000_000;

    private @Nullable FrameStatus status;
    private long sampleStartNs;
    private int sampledFrames;

    /** {@code null} until a frame is traced. */
    @Nullable FrameStatus status() {
        return this.status;
    }

    void reset() {
        this.status = null;
    }

    /** @param traced the frame that was just traced, whose interval is not known yet */
    void record(FrameStatus traced) {
        long now = System.nanoTime();
        if (this.status == null || !this.status.hasSetupOf(traced)) {
            // Shows what has changed at once. The rate follows after the first interval.
            this.status = traced;
            this.sampleStartNs = now;
            this.sampledFrames = 0;
            return;
        }

        this.sampledFrames++;
        if (now - this.sampleStartNs < SAMPLE_INTERVAL_NS) {
            return;
        }

        this.status = traced.withIntervalMs((now - this.sampleStartNs) / NS_PER_MS / this.sampledFrames);
        this.sampleStartNs = now;
        this.sampledFrames = 0;
    }
}
