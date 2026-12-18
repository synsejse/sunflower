package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * How much smaller than the screen the world is traced before FSR 4 makes the picture from it, in AMD's own steps
 * ({@code FfxApiUpscaleQualityMode}).
 */
public enum UpscalingMode implements NameableEnum {
    OFF(1),
    /** FSR only smooths the edges, in place of {@code TemporalAntiAliasingPass}. */
    NATIVE(1),
    QUALITY(1.5f),
    BALANCED(1.7f),
    PERFORMANCE(2),
    ULTRA_PERFORMANCE(3);

    /** The picture's width over the traced one, and the same upwards. */
    public final float ratio;
    private final String translationKey = "sunflower.config.fsr4." + this.name().toLowerCase(Locale.ROOT);

    UpscalingMode(float ratio) {
        this.ratio = ratio;
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }
}
