package com.synsenetwork.sunflower.client.render.post;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;

/**
 * How the light of the scene turns into the picture. The settings decide, or the photo mode while it is open.
 *
 * @param exposure   what all light is multiplied by, {@code frame.exposure}
 * @param contrast   the power that light is raised to around middle gray, 1 to leave it as it is
 * @param saturation as {@link SunflowerConfig#saturation}
 * @param warmth     from -1 for blue to 1 for orange, 0 to leave colors as they are
 * @param vignette   how much of {@link SunflowerConfig#vignette} there is, 1 for all of it
 */
public record PictureLook(float exposure, float contrast, float saturation, float warmth, float vignette) {
    public static PictureLook of(SunflowerConfig config) {
        return new PictureLook(config.exposure, 1, config.saturation, 0, config.vignette ? 1 : 0);
    }
}
