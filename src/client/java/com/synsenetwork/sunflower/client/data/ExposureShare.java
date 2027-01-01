package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code ExposureShare} in {@code photo_exposure_pass.slang}: what a frame adds to a long exposure.
 *
 * @param replaces      whether the average starts over with this frame
 * @param maxKeptWeight how much the frames before may count at most
 */
public record ExposureShare(boolean replaces, float weight, float maxKeptWeight) implements ShaderStruct {
    public static final int SIZE_BYTES = 12;

    @Override
    public void write(Std140Writer out) {
        out.put(this.replaces ? 1 : 0).put(this.weight).put(this.maxKeptWeight);
    }
}
