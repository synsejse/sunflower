package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;

/**
 * {@code WeatherPicture} in {@code weather_pass.slang}.
 *
 * @param offsetU how far off the middle of its pixels it shows the scene, as UV
 */
public record WeatherPicture(int width, int height, float offsetU, float offsetV) implements ShaderStruct {
    public static final int SIZE_BYTES = 16;

    @Override
    public void write(Std140Writer out) {
        out.put(this.width, this.height).put(this.offsetU, this.offsetV);
    }
}
