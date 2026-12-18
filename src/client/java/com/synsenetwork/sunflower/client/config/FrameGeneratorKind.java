package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/** Whose frame generation makes the pictures between the traced frames ({@code FrameGenerator}). */
public enum FrameGeneratorKind implements NameableEnum {
    FSR_4,
    FSR_3,
    DLSS;

    private final String translationKey = "sunflower.config.frame_generator." + this.name().toLowerCase(Locale.ROOT);

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }
}
