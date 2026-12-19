package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

/** The last traced frame, independent of the player's requested options and generated presents. */
public record FrameStatus(int tracedWidth, int tracedHeight, int width, int height,
                          @Nullable UpscalerKind upscaler, UpscalingMode mode,
                          @Nullable FrameGeneratorKind generator, DebugView view, double intervalMs) {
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
        return this.upscaler.getDisplayName().getString() + " · " + this.mode.getDisplayName().getString();
    }

    public String rate() {
        return this.intervalMs > 0
                ? String.format(Locale.ROOT, "%.0f traced FPS · %.2f ms", 1000 / this.intervalMs, this.intervalMs)
                : "Measuring traced FPS…";
    }
}
