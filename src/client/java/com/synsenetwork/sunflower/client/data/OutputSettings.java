package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code OutputSettings} in {@code display_mapping.slang}: how to bring the exposed picture to a display.
 *
 * @param headroom        peak brightness divided by paper white, or 0 for SDR
 * @param showsBrightness whether to show a map of the brightness in place of the picture
 * @param borderTint      ARGB of the world border's warning, 0 without
 * @param ditherFrame     counts the frames, for noise that differs between them
 * @param pictureScale    {@code FrameView.pictureScale}
 */
public record OutputSettings(float headroom, boolean showsBrightness, int borderTint, int ditherFrame,
                             float saturation, float sharpening, float vignette, float contrast, float warmth,
                             int pictureScale) implements ShaderStruct {
    public static final int SIZE_BYTES = 40;

    /** The same look for a file, which gets all pixels of the picture and nothing that only the screen shows. */
    public OutputSettings forFile(float headroom) {
        return new OutputSettings(headroom, false, 0, this.ditherFrame, this.saturation, this.sharpening,
                this.vignette, this.contrast, this.warmth, 1);
    }

    @Override
    public void write(Std140Writer out) {
        out.put(this.headroom)
                .put(this.showsBrightness ? 1 : 0)
                .put(this.borderTint)
                .put(this.ditherFrame)
                .put(this.saturation)
                .put(this.sharpening)
                .put(this.vignette)
                .put(this.contrast)
                .put(this.warmth)
                .put(this.pictureScale);
    }
}
