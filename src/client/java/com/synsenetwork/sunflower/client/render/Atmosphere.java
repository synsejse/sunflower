package com.synsenetwork.sunflower.client.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.data.worldgen.biome.OverworldBiomes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.nio.ByteBuffer;
import java.util.Map;

/**
 * What {@code sky.slang}, {@code fog.slang} and {@code volumetric.slang} need to know about the world: where its light
 * comes from, the weather, and the air or water around the camera. Whatever depends on where the camera is follows it
 * gradually.
 */
final class Atmosphere {
    // Frame.dimension in frame.slang.
    private static final int DIM_OVERWORLD = 0;
    private static final int DIM_NETHER = 1;
    private static final int DIM_END = 2;
    // Frame.cameraMedium in frame.slang.
    private static final int MEDIUM_AIR = 0;
    private static final int MEDIUM_WATER = 1;
    private static final int MEDIUM_LAVA = 2;
    private static final int MEDIUM_POWDER_SNOW = 3;

    /** Leans the path of sun and moon to the south, so that they are never overhead. ORBIT_AXIS in celestial.slang. */
    private static final float ORBIT_TILT = (float) Math.toRadians(-40);
    /** The sun's height, as the sine of its elevation, at which the moon takes over. Neither gives any light then. */
    private static final float HANDOVER_HEIGHT = -0.02F;
    /** How far from there either one gives all of its light. */
    private static final float HANDOVER_RANGE = 0.1F;
    /** Rain and thunder keep a trace of direct light, and with it of shadows. */
    private static final float RAIN_DIMMING = 0.85F;
    private static final float THUNDER_DIMMING = 0.6F;
    private static final Vector3fc END_LIGHT_DIRECTION = new Vector3f(0.48F, 0.74F, -0.47F).normalize();

    /** Linear. */
    private static final Map<ResourceKey<Biome>, Vector3fc> NETHER_HAZE = Map.of(
            Biomes.NETHER_WASTES, new Vector3f(0.150F, 0.042F, 0.020F),
            Biomes.CRIMSON_FOREST, new Vector3f(0.170F, 0.016F, 0.014F),
            Biomes.WARPED_FOREST, new Vector3f(0.022F, 0.076F, 0.084F),
            Biomes.BASALT_DELTAS, new Vector3f(0.078F, 0.072F, 0.078F),
            Biomes.SOUL_SAND_VALLEY, new Vector3f(0.036F, 0.074F, 0.104F));
    /** Linear, for those caves whose fog isn't {@link #CAVE_FOG}. */
    private static final Map<ResourceKey<Biome>, Vector3fc> CAVE_FOG_BY_BIOME = Map.of(
            Biomes.LUSH_CAVES, new Vector3f(0.016F, 0.026F, 0.017F),
            Biomes.DRIPSTONE_CAVES, new Vector3f(0.027F, 0.021F, 0.017F),
            Biomes.SULFUR_CAVES, new Vector3f(0.036F, 0.033F, 0.010F),
            Biomes.DEEP_DARK, new Vector3f(0.006F, 0.013F, 0.017F));
    private static final Vector3fc CAVE_FOG = new Vector3f(0.017F, 0.020F, 0.028F);
    private static final Vector3fc ICE_CAVE_FOG = new Vector3f(0.018F, 0.027F, 0.040F);

    /** How thick the air is compared to that of most biomes. */
    private static final Map<ResourceKey<Biome>, Float> HAZE = Map.of(
            Biomes.PALE_GARDEN, 2.6F, Biomes.SWAMP, 1.8F, Biomes.MANGROVE_SWAMP, 1.8F);
    private static final float SNOWY_HAZE = 1.3F;
    private static final float DRY_HAZE = 0.6F;
    /** Vanilla's limit between snow and rain. */
    private static final float SNOW_TEMPERATURE = 0.15F;

    /** Vanilla's fog colors are darker than the haze above. */
    private static final float VANILLA_FOG_GAIN = 2.5F;
    private static final Vector3fc PLAINS_SKY = ARGB.vector3fFromRGB24(OverworldBiomes.calculateSkyColor(0.8F));

    /** After three times as long, 95 % of a biome's color or a cave's darkness has arrived. */
    private static final float BLEND_SECONDS = 0.5F;
    private static final int ANIMATION_PERIOD_TICKS = 72_000;

    /** From this much sky light on, nowhere counts as a cave. */
    private static final float CAVE_MAX_SKY_LIGHT = 8;
    /** Blocks of height between the camera and the surface, so that houses aren't caves. */
    private static final float CAVE_MIN_DEPTH = 6;
    private static final float CAVE_FULL_DEPTH = 18;
    /**
     * World positions repeat after this many blocks, which keeps them exact in floats. Centered on 0, so that the jump
     * in the noise made from them is nowhere near spawn.
     */
    private static final double WORLD_PERIOD = 65_536;
    /** How far one sees with each effect, as in vanilla. */
    private static final float BLINDNESS_RANGE = 5;
    private static final float DARKNESS_RANGE = 15;
    private static final float TICKS_PER_SECOND = 20;

    private final Vector3f biomeColor = new Vector3f();
    private final Vector3f underwaterColor = new Vector3f();
    private final Vector3f caveFogColor = new Vector3f();
    private float caveFactor;
    private float haze;
    /** Whether the values above belong to this world. */
    private boolean hasSurroundings;
    private long lastUpdateNs;

    /** Makes the next frame take on its surroundings at once, as after a change of world. */
    void reset() {
        this.hasSurroundings = false;
    }

    /** Writes the 64 bytes of {@code Frame} from {@code sunDirection} on, and follows the camera's surroundings. */
    void writeSky(ByteBuffer out, int offset, LevelRenderState state) {
        var level = Minecraft.getInstance().level;
        var sky = state.skyRenderState;
        float partialTicks = state.worldPartialTicks;
        float rain = level.getRainLevel(partialTicks);
        float thunder = level.getThunderLevel(partialTicks);

        float sunHeight = Mth.cos(sky.sunAngle);
        var sun = new Vector3f(
                -Mth.sin(sky.sunAngle), sunHeight * Mth.cos(ORBIT_TILT), -sunHeight * Mth.sin(ORBIT_TILT));
        Vector3fc light = sun;
        float strength = 0;
        switch (sky.skybox) {
            case OVERWORLD -> {
                float aboveHandover = sun.y - HANDOVER_HEIGHT;
                light = aboveHandover >= 0 ? sun : sun.negate(new Vector3f());
                strength = Mth.smoothstep(Math.min(Math.abs(aboveHandover) / HANDOVER_RANGE, 1))
                        * (1 - RAIN_DIMMING * rain) * (1 - THUNDER_DIMMING * thunder);
            }
            case END -> {
                light = END_LIGHT_DIRECTION;
                strength = 1;
            }
            case NONE -> {
            }
        }

        this.followCamera(level, state);

        sun.get(offset, out);
        out.putInt(offset + 12, switch (sky.skybox) {
            case OVERWORLD -> DIM_OVERWORLD;
            case NONE -> DIM_NETHER;
            case END -> DIM_END;
        });
        light.get(offset + 16, out);
        out.putFloat(offset + 28, strength);
        this.biomeColor.get(offset + 32, out);
        out.putFloat(offset + 44, rain);
        out.putFloat(offset + 48, thunder);
        out.putInt(offset + 52, sky.moonPhase.index());
        out.putFloat(offset + 56, (state.gameTime % ANIMATION_PERIOD_TICKS + partialTicks) / TICKS_PER_SECOND);
    }

    /** Writes the 76 bytes of {@code Frame} from {@code cameraWorldPosition} on. Only after {@link #writeSky}. */
    void writeFog(ByteBuffer out, int offset, LevelRenderState state) {
        var minecraft = Minecraft.getInstance();
        var camera = state.cameraRenderState;
        var sky = state.skyRenderState;

        out.putFloat(offset, (float) Math.IEEEremainder(camera.pos.x, WORLD_PERIOD));
        out.putFloat(offset + 4, (float) camera.pos.y);
        out.putFloat(offset + 8, (float) Math.IEEEremainder(camera.pos.z, WORLD_PERIOD));
        out.putFloat(offset + 12, minecraft.options.getEffectiveRenderDistance() * 16.0F);

        var viewer = minecraft.gameRenderer.mainCamera().entity();
        // Vanilla lets spectators see through lava and snow too.
        boolean seesThrough = viewer != null && viewer.isSpectator();
        this.underwaterColor.get(offset + 16, out);
        out.putInt(offset + 28, switch (camera.fogType) {
            case WATER -> MEDIUM_WATER;
            case LAVA -> seesThrough ? MEDIUM_AIR : MEDIUM_LAVA;
            case POWDER_SNOW -> seesThrough ? MEDIUM_AIR : MEDIUM_POWDER_SNOW;
            case ATMOSPHERIC, NONE -> MEDIUM_AIR;
        });
        this.caveFogColor.get(offset + 32, out);
        out.putFloat(offset + 44, this.caveFactor);

        Vec3.directionFromRotation(sky.endFlashXAngle, sky.endFlashYAngle).toVector3f().get(offset + 48, out);
        out.putFloat(offset + 60, sky.skybox == Skybox.END ? sky.endFlashIntensity : 0);

        float blindness = 0;
        float darkness = 0;
        if (viewer instanceof LivingEntity living) {
            var blindnessEffect = living.getEffect(MobEffects.BLINDNESS);
            if (blindnessEffect != null) {
                blindness = blindnessEffect.isInfiniteDuration()
                        ? 1 : Math.min(blindnessEffect.getDuration() / TICKS_PER_SECOND, 1);
            }
            var darknessEffect = living.getEffect(MobEffects.DARKNESS);
            if (darknessEffect != null) {
                darkness = darknessEffect.getBlendFactor(living, state.worldPartialTicks);
            }
        }
        out.putFloat(offset + 64, this.haze);
        out.putFloat(offset + 68, Math.max(blindness, darkness));
        out.putFloat(offset + 72, blindness > 0 ? BLINDNESS_RANGE : DARKNESS_RANGE);
    }

    private void followCamera(ClientLevel level, LevelRenderState state) {
        BlockPos position = state.cameraRenderState.blockPos;
        Skybox skybox = state.skyRenderState.skybox;
        Holder<Biome> biome = level.getBiome(position);
        boolean snowy = biome.value().getBaseTemperature() < SNOW_TEMPERATURE;

        Vector3fc skyTarget = this.skyColor(biome, skybox, state.worldPartialTicks);
        Vector3f waterTarget = ARGB.vector3fFromRGB24(biome.value().getWaterColor());
        // Squared is close enough to sRGB decoding.
        waterTarget.mul(waterTarget);
        Vector3fc caveTarget = biome.unwrapKey().map(CAVE_FOG_BY_BIOME::get).orElse(snowy ? ICE_CAVE_FOG : CAVE_FOG);
        float usualHaze = snowy ? SNOWY_HAZE : biome.value().hasPrecipitation() ? 1 : DRY_HAZE;
        float hazeTarget = biome.unwrapKey().map(HAZE::get).orElse(usualHaze);

        float caveTargetFactor = 0;
        if (skybox == Skybox.OVERWORLD) {
            float shade = 1 - level.getBrightness(LightLayer.SKY, position) / CAVE_MAX_SKY_LIGHT;
            float depth = level.getHeight(Heightmap.Types.MOTION_BLOCKING, position) - position.getY();
            caveTargetFactor = Mth.clamp(shade, 0, 1)
                    * Mth.clamp((depth - CAVE_MIN_DEPTH) / (CAVE_FULL_DEPTH - CAVE_MIN_DEPTH), 0, 1);
        }

        long now = System.nanoTime();
        float seconds = (now - this.lastUpdateNs) * 1e-9F;
        this.lastUpdateNs = now;
        float blend = this.hasSurroundings ? 1 - (float) Math.exp(-seconds / BLEND_SECONDS) : 1;
        this.hasSurroundings = true;

        this.biomeColor.lerp(skyTarget, blend);
        this.underwaterColor.lerp(waterTarget, blend);
        this.caveFogColor.lerp(caveTarget, blend);
        this.caveFactor = Mth.lerp(blend, this.caveFactor, caveTargetFactor);
        this.haze = Mth.lerp(blend, this.haze, hazeTarget);
    }

    private Vector3fc skyColor(Holder<Biome> biome, Skybox skybox, float partialTicks) {
        return switch (skybox) {
            case OVERWORLD -> biome.value().getAttributes().applyModifier(EnvironmentAttributes.SKY_COLOR, PLAINS_SKY)
                    .div(PLAINS_SKY, new Vector3f());
            case NONE -> biome.unwrapKey().map(NETHER_HAZE::get).orElseGet(() -> {
                Vector3fc fog = Minecraft.getInstance().gameRenderer.mainCamera().attributeProbe()
                        .getValue(EnvironmentAttributes.FOG_COLOR, partialTicks);
                return fog.mul(fog, new Vector3f()).mul(VANILLA_FOG_GAIN);
            });
            case END -> new Vector3f(1);
        };
    }
}
