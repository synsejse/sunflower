package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * How the outline of the targeted block looks while tracing. The order is that of Complementary Shaders'
 * {@code SELECT_OUTLINE}, and {@code STYLE_*} in {@code selection_outline_pass.slang}.
 */
public enum SelectionOutlineStyle implements NameableEnum {
    OFF,
    /** Vanilla's own black lines. */
    DEFAULT,
    RAINBOW,
    CUSTOM_COLOR,
    /** Bright on dark blocks and dark on bright ones. */
    VERSATILE;

    private final String translationKey =
            "sunflower.config.selection_outline." + this.name().toLowerCase(Locale.ROOT);

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }

    public Component description() {
        return Component.translatable(this.translationKey + ".desc");
    }
}
