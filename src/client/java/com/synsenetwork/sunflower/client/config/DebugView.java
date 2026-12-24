package com.synsenetwork.sunflower.client.config;

import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * What to show in place of the finished frame: first the surfaces, then the light on them, then what is in front of
 * them. Up to {@code RECONSTRUCTION_GUIDES} the order is that of {@code DebugView} in {@code frame.slang}, and
 * {@code composite_pass.slang} draws all but {@code WIREFRAME}, which traces the triangles directly, and
 * {@code RECONSTRUCTION_GUIDES}, which comes from {@code reconstruction_guides_pass.slang}.
 * {@code HDR_BRIGHTNESS} comes after post-processing, from {@code HdrOutput}.
 */
public enum DebugView implements NameableEnum {
    NONE,
    ALBEDO,
    NORMALS,
    GEOMETRIC_NORMALS,
    WIREFRAME,
    ROUGHNESS,
    MATERIAL,
    EMISSION,
    LIGHT_LEVELS,
    VIEW_Z,
    MOTION_VECTORS,
    MOTION_REPROJECTION,
    SUN_SHADOW,
    NOISY_SUN_SHADOW,
    RESTIR_DI,
    DIFFUSE_GI,
    NOISY_DIFFUSE,
    SPECULAR_GI,
    NOISY_SPECULAR,
    LIGHT_CHANGE,
    TRANSLUCENT,
    TRANSMISSION,
    REFRACTION,
    VOLUMETRICS,
    CLOUDS,
    RECONSTRUCTION_GUIDES,
    HDR_BRIGHTNESS;

    private final String translationKey = "sunflower.config.debug_view." + this.name().toLowerCase(Locale.ROOT);

    @Override
    public Component getDisplayName() {
        return Component.translatable(this.translationKey);
    }

    public Component description() {
        return Component.translatable(this.translationKey + ".desc");
    }

    /**
     * The view to trace or composite instead of the picture. {@code NONE} for a view of the
     * finished picture, which needs the frame as it is without a view.
     */
    public DebugView bufferView() {
        return this == HDR_BRIGHTNESS ? NONE : this;
    }

    /** Whether it shows light as it was traced, in place of what the denoisers make of it. */
    public boolean showsNoisyLight() {
        return this == NOISY_SUN_SHADOW || this == NOISY_DIFFUSE || this == NOISY_SPECULAR;
    }
}
