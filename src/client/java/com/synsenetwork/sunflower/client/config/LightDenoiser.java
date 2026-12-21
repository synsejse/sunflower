package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/** Which of NRD's denoisers smooths diffuse light and reflections ({@code FrameDenoisers}). */
public enum LightDenoiser implements NameableEnum {
    RELAX,
    REBLUR;

    private final String translationKey = "sunflower.config.light_denoiser." + this.name().toLowerCase(Locale.ROOT);

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }
}
