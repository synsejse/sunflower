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

    @SerialEntry(comment = "Trace ray-traced sun shadow rays.")
    public boolean sunShadows = true;

    @SerialEntry(comment = "Direct sunlight brightness multiplier (0.2 to 2.5).")
    public float sunIntensity = 1.0f;

    @SerialEntry(comment = "Sky and ambient fill brightness multiplier (0.0 to 2.5).")
    public float ambientIntensity = 1.0f;

    @SerialEntry(comment = "Block light (torches, lanterns, glowstone) brightness multiplier (0.0 to 2.5).")
    public float blockLightIntensity = 1.0f;

    @SerialEntry(comment = "Filmic tonemapping exposure multiplier (0.25 to 2.5).")
    public float exposure = 1.0f;

    @SerialEntry(comment = "Maximum chunk radius for compiling off-screen shadow casters (0 to 32; clamped to render distance).")
    public int offscreenChunkRadius = 16;

    @SerialEntry(comment = "Maximum new terrain section BLAS builds per frame (8 to 256).")
    public int blasBuildsPerFrame = 64;

    @SerialEntry(comment = "Show one of the renderer's internal images instead of the finished frame (NONE, ALBEDO, "
            + "NORMALS, VIEW_Z, MOTION_VECTORS, MOTION_REPROJECTION, SUN_SHADOW).")
    public DebugView debugView = DebugView.NONE;
}
