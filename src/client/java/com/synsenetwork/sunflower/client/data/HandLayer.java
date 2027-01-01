package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code HandLayer} in {@code hand_overlay_pass.slang}.
 *
 * @param areaX      the corner of the part of the display that the hands are in, in pixels
 * @param glows      whether their glow reaches all of the display
 * @param frameIndex counts the frames, for noise that differs between them
 */
public record HandLayer(int areaX, int areaY, int areaWidth, int areaHeight, int displayWidth, int displayHeight,
                        boolean glows, int frameIndex) implements ShaderStruct {
    public static final int SIZE_BYTES = 32;

    @Override
    public void write(Std140Writer out) {
        out.put(this.areaX, this.areaY)
                .put(this.areaWidth, this.areaHeight)
                .put((float) this.displayWidth, (float) this.displayHeight)
                .put(this.glows ? 1 : 0)
                .put(this.frameIndex);
    }
}
