package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code PostSettings} in {@code post_settings.slang}.
 *
 * @param bloomStrength the share of bloom in the picture, 0 without
 * @param eyeAdaptation how far the exposure follows the brightness of the picture, from 0 to 1
 * @param overscanX     how much wider than the display the picture is
 * @param overscanY     the same for its height
 * @param secondsPassed since the last frame that did so, negative if there is none
 */
public record PostSettings(float bloomStrength, float eyeAdaptation, float overscanX, float overscanY,
                           float secondsPassed) implements ShaderStruct {
    public static final int SIZE_BYTES = 32;

    @Override
    public void write(Std140Writer out) {
        out.put(this.bloomStrength)
                .put(this.eyeAdaptation)
                .put(this.overscanX, this.overscanY)
                .put(this.secondsPassed)
                .alignToStruct();
    }
}
