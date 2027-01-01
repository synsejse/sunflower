package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code HandSettings} in {@code hand_settings.slang}.
 *
 * @param areaX         the corner of the part of the display that the hands are in, in pixels
 * @param secondsPassed since the light at the camera was gathered last, negative if it has nothing to go on from
 * @param bloomStrength {@link PostSettings#bloomStrength} if the hands hold a light, which glows then, and 0 otherwise
 */
public record HandSettings(int areaX, int areaY, int areaWidth, int areaHeight, int displayWidth, int displayHeight,
                           float secondsPassed, float saturation, boolean vignette, float eyeAdaptation,
                           float bloomStrength) implements ShaderStruct {
    public static final int SIZE_BYTES = 48;

    @Override
    public void write(Std140Writer out) {
        out.put(this.areaX, this.areaY)
                .put(this.areaWidth, this.areaHeight)
                .put(this.displayWidth, this.displayHeight)
                .put(this.secondsPassed)
                .put(this.saturation)
                .put(this.vignette ? 1 : 0)
                .put(this.eyeAdaptation)
                .put(this.bloomStrength)
                .alignToStruct();
    }
}
