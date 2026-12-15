package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.Sunflower;
import dev.isxander.yacl3.config.v2.api.ConfigClassHandler;
import dev.isxander.yacl3.config.v2.api.SerialEntry;
import dev.isxander.yacl3.config.v2.api.serializer.GsonConfigSerializerBuilder;
import net.fabricmc.loader.api.FabricLoader;

/** Persistent client settings stored at {@code config/sunflower.json5}. */
public final class SunflowerConfig {
    public static final ConfigClassHandler<SunflowerConfig> HANDLER = ConfigClassHandler
            .createBuilder(SunflowerConfig.class)
            .id(Sunflower.id("config"))
            .serializer(config -> GsonConfigSerializerBuilder.create(config)
                    .setPath(FabricLoader.getInstance().getConfigDir().resolve("sunflower.json5"))
                    .setJson5(true)
                    .build())
            .build();

    @SerialEntry(comment = "Enable Sunflower hardware ray tracing. Also toggled in-game with F7.")
    public boolean enabled = true;

    @SerialEntry(comment = "Trace shadow rays toward the sun, the moon, or the End's light.")
    public boolean sunShadows = true;

    @SerialEntry(comment = "Trace light that other surfaces and the sky cast on each surface.")
    public boolean diffuseGi = true;

    @SerialEntry(comment = "Trace reflections.")
    public boolean specularReflections = true;

    @SerialEntry(comment = "Let every light-emitting block light its surroundings and cast shadows. Without it, "
            + "vanilla's block light does.")
    public boolean emissiveLights = true;

    @SerialEntry(comment = "Roughness of all surfaces (0.05 for polished, to 1.0 for matte).")
    public float defaultRoughness = 0.85f;

    @SerialEntry(comment = "Direct sunlight and moonlight brightness multiplier (0.2 to 2.5).")
    public float sunIntensity = 1.0f;

    @SerialEntry(comment = "Sky and ambient fill brightness multiplier (0.0 to 2.5).")
    public float ambientIntensity = 1.0f;

    @SerialEntry(comment = "Block light (torches, lanterns, glowstone) brightness multiplier (0.0 to 2.5).")
    public float blockLightIntensity = 1.0f;

    @SerialEntry(comment = "Filmic tonemapping exposure multiplier (0.25 to 2.5).")
    public float exposure = 1.0f;

    @SerialEntry(comment = "Let distant terrain fade into haze, caves into darkness, and the world's edge into the sky.")
    public boolean fog = true;

    @SerialEntry(comment = "Show the rays of sun and moon in the air, the Nether's storm, and the End's beams.")
    public boolean volumetricLight = true;

    @SerialEntry(comment = "Let smoke drift through the rays of sun and moon.")
    public boolean lightshaftSmoke = true;

    @SerialEntry(comment = "Let light-emitting blocks glow in the air around them. Needs emissiveLights.")
    public boolean coloredLightFog = true;

    @SerialEntry(comment = "Brightness multiplier for everything that glows in the air (0.0 to 2.0).")
    public float volumetricIntensity = 1.0f;

    // --- Milestone #5 ---
    @SerialEntry(comment = "Let bright things glow softly on screen.")
    public boolean bloom = true;

    @SerialEntry(comment = "How much of the picture is that glow (0.0 to 0.32).")
    public float bloomStrength = 0.12f;

    @SerialEntry(comment = "Let distant lights glow more at night, in rain, in caves, under water and in the Nether. "
            + "Needs bloom.")
    public boolean bloomFog = true;

    @SerialEntry(comment = "Keep distant lights bright by widening them.")
    public boolean distantLightBokeh = true;

    @SerialEntry(comment = "Color saturation (0.0 to 2.0).")
    public float saturation = 1.20f;

    @SerialEntry(comment = "Darken the corners of the picture a little.")
    public boolean vignette = true;

    @SerialEntry(comment = "Sharpen the picture a little.")
    public boolean sharpening = true;

    @SerialEntry(comment = "Maximum chunk radius for compiling off-screen shadow casters (0 to 32; clamped to render distance).")
    public int offscreenChunkRadius = 16;

    @SerialEntry(comment = "Maximum new terrain section BLAS builds per frame (8 to 256).")
    public int blasBuildsPerFrame = 64;

    @SerialEntry(comment = "Show one of the renderer's internal images instead of the finished frame (NONE, ALBEDO, "
            + "NORMALS, VIEW_Z, MOTION_VECTORS, MOTION_REPROJECTION, SUN_SHADOW, RESTIR_DI, "
            + "DIFFUSE_GI, SPECULAR_GI, VOLUMETRICS).")
    public DebugView debugView = DebugView.NONE;
}
