package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/** Whose upscaling makes the picture from a frame that was traced smaller ({@code Upscaler}). */
public enum UpscalerKind implements NameableEnum {
    FSR_4,
    FSR_3,
    DLSS,
    /** Smooths the light too, in place of {@code FrameDenoisers}. */
    DLSS_RAY_RECONSTRUCTION;

    private final String translationKey = "sunflower.config.upscaler." + this.name().toLowerCase(Locale.ROOT);

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }
}
