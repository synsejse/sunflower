package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/** What to show in place of the finished frame. The order is that of {@code DebugView} in {@code frame.slang}. */
public enum DebugView implements NameableEnum {
    NONE,
    ALBEDO,
    NORMALS,
    VIEW_Z,
    MOTION_VECTORS,
    MOTION_REPROJECTION,
    SUN_SHADOW,
    RESTIR_DI,
    DIFFUSE_GI,
    SPECULAR_GI,
    VOLUMETRICS,
    RADIANCE_CACHE,
    LIGHT_CHANGE;

    private final String translationKey = "sunflower.config.debug_view." + this.name().toLowerCase(Locale.ROOT);

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }

    public Component description() {
        return Component.translatable(this.translationKey + ".desc");
    }
}
