package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * What a traced frame was made of, as opposed to what the settings ask for.
 *
 * @param upscaler   {@code null} if the frame was traced as large as it is shown
 * @param generator  whose picture was shown before it, {@code null} without one
 * @param intervalMs the average time between such frames, 0 until it is measured
 */
public record FrameStatus(int tracedWidth, int tracedHeight, int width, int height,
                          @Nullable UpscalerKind upscaler, UpscalingMode mode,
                          @Nullable FrameGeneratorKind generator, DebugView view, double intervalMs) {
    /** Whether {@code other} only differs in how fast the frames come. */
    boolean hasSetupOf(FrameStatus other) {
        return this.equals(other.withIntervalMs(this.intervalMs));
    }

    FrameStatus withIntervalMs(double newIntervalMs) {
        return new FrameStatus(this.tracedWidth, this.tracedHeight, this.width, this.height, this.upscaler,
                this.mode, this.generator, this.view, newIntervalMs);
    }

    public String resolution() {
        return this.tracedWidth + "×" + this.tracedHeight + " → " + this.width + "×" + this.height;
    }

    public String processing() {
        if (this.view != DebugView.NONE) {
            return this.view.getDisplayName().getString();
        }
        if (this.upscaler == null) {
            return "Native";
        }
        return this.upscaler.getDisplayName().getString() + " " + this.mode.getDisplayName().getString();
    }

    public String rate() {
        return this.intervalMs > 0
                ? String.format(Locale.ROOT, "%.0f traced FPS (%.2f ms)", 1000 / this.intervalMs, this.intervalMs)
                : "Measuring traced FPS…";
    }
}
