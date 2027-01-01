package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code DisplaySettings} in {@code hdr_present_pass.slang}.
 *
 * @param hasPicture whether the main target got the backdrop of a picture this frame
 * @param isHdr10    Rec. 2020 colors with the PQ curve, and otherwise scRGB
 */
public record DisplaySettings(float paperWhiteNits, float peakNits, boolean hasPicture, boolean isHdr10)
        implements ShaderStruct {
    public static final int SIZE_BYTES = 16;

    @Override
    public void write(Std140Writer out) {
        out.put(this.paperWhiteNits)
                .put(this.peakNits)
                .put(this.hasPicture ? 1 : 0)
                .put(this.isHdr10 ? 1 : 0);
    }
}
