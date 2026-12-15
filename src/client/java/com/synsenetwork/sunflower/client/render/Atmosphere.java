package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.Wind;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biome.Precipitation;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Map;

/**
 * What {@code atmosphere.slang}, {@code fog.slang} and {@code volumetric.slang} need to know about the world: the time of
 * day, the weather, and the air or water around the camera. The numbers are the uniforms that Complementary Shaders
 * computes its colors from, with the same curves and the same delays, so that its formulas work here unchanged.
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

    /** Leans the path of sun and moon to the south, so that they are never overhead. */
    private static final float ORBIT_TILT = (float) Math.toRadians(-40);
    /** Days start at sunrise. The moon lights the world in between these, when the sun has just set and nearly risen. */
    private static final float MOONLIGHT_START = 0.5325F;
    private static final float MOONLIGHT_END = 0.9675F;
    /** How far along its path, in days, what covers the moon lies beside it while it is neither full nor new. */
    private static final float MOON_COVER_OFFSET = 0.0055F;
    private static final int NEW_MOON = 4;
    private static final Vector3fc END_LIGHT_DIRECTION = new Vector3f(0, 1, 0);

    /** Gamma-encoded. */
    private static final Map<ResourceKey<Biome>, Vector3fc> NETHER_COLORS = Map.of(
            Biomes.NETHER_WASTES, new Vector3f(0.4F, 0.14F, 0.06F),
            Biomes.CRIMSON_FOREST, new Vector3f(0.36F, 0.07F, 0.05F),
            Biomes.WARPED_FOREST, new Vector3f(0.18F, 0.1F, 0.25F),
            Biomes.BASALT_DELTAS, new Vector3f(0.25F, 0.235F, 0.23F),
            Biomes.SOUL_SAND_VALLEY, new Vector3f(0.1F, 0.24F, 0.24F));
    private static final Vector3fc NO_COLOR = new Vector3f();

    private static final int ANIMATION_PERIOD_TICKS = 72_000;
    private static final float TICKS_PER_SECOND = 20;
    /** After which everything that drifts with the time of day is back where it was. */
    private static final int DRIFT_PERIOD_TICKS = 40_000;
    private static final float MAX_LIGHT_LEVEL = 15;
    // --- Milestone #8 ---
    private static final int DAY_TICKS = 24_000;
    /** After which the stars and nebulae of a night come back. */
    private static final int NIGHT_SKY_PERIOD_DAYS = 100;
    /** Complementary starts here rather than at 0, where the nebulae hardly move. */
    private static final int NIGHT_SKY_FIRST_DAY = 5;
    /** The ground needs to be at least this wet for a rainbow, where 1 is after a long rain. */
    private static final float RAINBOW_MIN_WETNESS = 1 / 3.0F;
    private static final float RAINBOW_MAX = 0.85F;
    // --- End of milestone #8 ---
    /**
     * World positions repeat after this many blocks, which keeps them exact in floats. Storm, smoke and waves have the
     * same period, so that no seam shows. Centered on 0, where the End's beams don't notice it.
     */
    private static final double WORLD_PERIOD = 64_000;
    // --- Milestone #6 ---
    /** After this many blocks the noise of clouds and their shadows repeats, so that they show no seam. */
    private static final double CLOUD_PERIOD = 25_000;
    /** After which clouds and their shadows have drifted back to where they were. */
    private static final int CLOUD_PERIOD_TICKS = 800_000;
    /** Complementary Shaders' clouds are five days ahead of the world. */
    private static final int CLOUD_START_TICKS = 120_000;
    // --- End of milestone #6 ---
    /** A camera that moves further than this in a frame has been teleported. */
    private static final double TELEPORT_BLOCKS = 32;

    private final Smoothed rain = new Smoothed(0.3F, 0.3F);
    private final Smoothed skyLight = new Smoothed(0.5F, 0.5F);
    private final Smoothed dry = new Smoothed(2, 1);
    private final Smoothed snowy = new Smoothed(2, 1);
    private final Smoothed paleGarden = new Smoothed(1.5F, 1.5F);
    private final Smoothed sulfurCaves = new Smoothed(1.5F, 1.5F);
    private final Smoothed[] netherColor = {
            new Smoothed(1.5F, 1.5F), new Smoothed(1.5F, 1.5F), new Smoothed(1.5F, 1.5F)};
    /** How much of the Nether's color is that of a biome with its own. */
    private final Smoothed netherColorShare = new Smoothed(1.5F, 1.5F);
    private final Smoothed endFlash = new Smoothed(0.1F, 1);
    // --- Milestone #8 ---
    private final Smoothed rainy = new Smoothed(2, 1);
    /** Takes as long to dry as Iris' {@code wetness}. */
    private final Smoothed wetness = new Smoothed(30, 30);
    // --- End of milestone #8 ---
    private final LightshaftSense lightshafts = new LightshaftSense();
    /** {@code null} if the values above belong to another world. */
    private @Nullable Vec3 lastCamera;
    private long lastUpdateNs;

    /** Makes the next frame take on its surroundings at once, as after a change of world. */
    void reset() {
        this.lastCamera = null;
    }

    /**
     * Writes the 64 bytes of {@code Frame} from {@code sunDirection} on, the 132 bytes from
     * {@code cameraWorldPosition} on and the 8 bytes from {@code nightSkySeconds} on.
     */
    void write(ByteBuffer out, int skyOffset, int fogOffset, int nightSkyOffset, LevelRenderState state,
               CameraView view) {
        var minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Skybox skybox = state.skyRenderState.skybox;
        Entity viewer = minecraft.gameRenderer.mainCamera().entity();
        float partialTicks = state.worldPartialTicks;

        long now = System.nanoTime();
        boolean continues = this.lastCamera != null
                && this.lastCamera.distanceToSqr(view.camera()) < TELEPORT_BLOCKS * TELEPORT_BLOCKS;
        float seconds = continues ? (now - this.lastUpdateNs) * 1e-9F : Float.POSITIVE_INFINITY;
        // It stays as wet as it is for someone who teleports within the world.
        float worldSeconds = this.lastCamera != null
                ? (now - this.lastUpdateNs) * 1e-9F : Float.POSITIVE_INFINITY;
        this.lastCamera = view.camera();
        this.lastUpdateNs = now;

        float skyAngle = state.skyRenderState.sunAngle / Mth.TWO_PI;
        Vector3f sun = this.onOrbit(skyAngle);
        float day = this.timeOfDay(Mth.frac(skyAngle + 0.25F));
        boolean moonlit = day >= MOONLIGHT_START && day <= MOONLIGHT_END;
        Vector3fc light = switch (skybox) {
            case OVERWORLD -> moonlit ? sun.negate(new Vector3f()) : sun;
            case END -> END_LIGHT_DIRECTION;
            case NONE -> sun;
        };
        float sunVisibility = Math.clamp(sun.y + 0.0625F, 0, 0.125F) * 8;
        float settled = Mth.square(Math.abs(sunVisibility - 0.5F) * 2);

        sun.get(skyOffset, out);
        out.putInt(skyOffset + 12, switch (skybox) {
            case OVERWORLD -> DIM_OVERWORLD;
            case NONE -> DIM_NETHER;
            case END -> DIM_END;
        });
        light.get(skyOffset + 16, out);
        out.putFloat(skyOffset + 28, switch (skybox) {
            case OVERWORLD -> settled * settled;
            case NONE -> 0;
            case END -> 1;
        });
        this.followNether(level, state, seconds).get(skyOffset + 32, out);
        float rain = level.getRainLevel(partialTicks);
        float rainFactor = this.rain.follow(rain, seconds);
        out.putFloat(skyOffset + 44, rainFactor)
                .putFloat(skyOffset + 48, rain)
                .putInt(skyOffset + 52, state.skyRenderState.moonPhase.index())
                .putFloat(skyOffset + 56,
                        (state.gameTime % ANIMATION_PERIOD_TICKS + partialTicks) / TICKS_PER_SECOND)
                .putFloat(skyOffset + 60,
                        level.getOverworldClockTime() % DRIFT_PERIOD_TICKS / TICKS_PER_SECOND);

        this.writeCamera(out, fogOffset, state, viewer);
        float skyLight = level.getBrightness(LightLayer.SKY, state.cameraRenderState.blockPos) / MAX_LIGHT_LEVEL;
        out.putFloat(fogOffset + 44, this.skyLight.follow(skyLight, seconds));
        this.writeEndFlash(out, fogOffset + 48, state, seconds);
        this.moonCover(skyAngle, day, state.skyRenderState.moonPhase.index()).get(fogOffset + 64, out);
        out.putFloat(fogOffset + 76, switch (skybox) {
            case OVERWORLD -> this.lightshafts.followCanopy(level, view, light, seconds);
            case NONE -> 0;
            case END -> this.lightshafts.followDragonFight(
                    minecraft.gui.hud.getBossOverlay().shouldCreateWorldFog(), seconds);
        });

        float noon = Math.max(Mth.sin(day * Mth.TWO_PI), 0);
        out.putFloat(fogOffset + 80, (float) Math.sqrt(noon))
                .putFloat(fogOffset + 84, Math.max(-Mth.sin(day * Mth.TWO_PI), 0))
                .putFloat(fogOffset + 88, sun.y < 0
                        ? Math.clamp(sun.y + 0.375F, 0, 0.75F) / 0.75F
                        : Math.clamp(sun.y + 0.03125F, 0, 0.0625F) / 0.0625F)
                .putFloat(fogOffset + 92, sunVisibility);
        this.writeBiome(out, fogOffset + 96, level, state, seconds);
        out.putFloat(fogOffset + 112, Math.clamp(minecraft.options.gamma().get().floatValue(), 0, 1));
        this.writeEffects(out, fogOffset + 116, viewer, partialTicks);

        var fog = state.cameraRenderState.fogData;
        out.putFloat(fogOffset + 124, fog.environmentalStart)
                .putFloat(fogOffset + 128, 1 / Math.max(fog.environmentalEnd - fog.environmentalStart, 1e-3F));

        // --- Milestone #8 ---
        float wetness = this.wetness.follow(rain, worldSeconds);
        float rainy = this.rainy.follow(this.precipitation(level, state) == Precipitation.RAIN ? 1 : 0, seconds);
        boolean rainbows = SunflowerConfig.HANDLER.instance().rainbows && skybox == Skybox.OVERWORLD;
        long nightSkyTicks = level.getOverworldClockTime() % (NIGHT_SKY_PERIOD_DAYS * DAY_TICKS)
                + NIGHT_SKY_FIRST_DAY * DAY_TICKS;
        out.putFloat(nightSkyOffset, nightSkyTicks / TICKS_PER_SECOND)
                .putFloat(nightSkyOffset + 4,
                        rainbows ? this.rainbow(sun.y, noon, wetness) * (1 - rainFactor) * rainy : 0);
        // --- End of milestone #8 ---
    }

    // --- Milestone #6 ---
    /** Writes the 12 bytes of {@code Frame} from {@code cloudSeconds} on. */
    void writeCloudDrift(ByteBuffer out, int offset, Vec3 camera) {
        long ticks = Minecraft.getInstance().level.getOverworldClockTime() + CLOUD_START_TICKS;
        out.putFloat(offset, Math.floorMod(ticks, CLOUD_PERIOD_TICKS) / TICKS_PER_SECOND)
                .putFloat(offset + 4, (float) Math.IEEEremainder(camera.x, CLOUD_PERIOD))
                .putFloat(offset + 8, (float) Math.IEEEremainder(camera.z, CLOUD_PERIOD));
    }
    // --- End of milestone #6 ---

    // --- Milestone #8 ---
    /** How strong a rainbow would be without clouds. There is none at noon, when it would lie below the horizon. */
    private float rainbow(float sunHeight, float noon, float wetness) {
        float strength = Math.clamp((sunHeight - 0.1F) / 0.15F, 0, 1);
        strength = Math.clamp(strength - Mth.square(Mth.square(noon)) * 8, 0, RAINBOW_MAX);

        float dryness = 1 - Math.max(wetness - RAINBOW_MIN_WETNESS, 0) * 1.5F;
        return strength * (1 - Mth.square(Mth.square(dryness)));
    }

    private Precipitation precipitation(ClientLevel level, LevelRenderState state) {
        var position = state.cameraRenderState.blockPos;
        return level.getBiome(position).value().getPrecipitationAt(position, level.getSeaLevel());
    }
    // --- End of milestone #8 ---

    // --- Milestone #7 ---
    /** What moves foliage in the frame that {@link #write} was last called for. Snow weighs the leaves down. */
    Wind wind(LevelRenderState state, SunflowerConfig config) {
        return new Wind(Wind.waveCamera(state.cameraRenderState.pos),
                (state.gameTime % ANIMATION_PERIOD_TICKS + state.worldPartialTicks) / TICKS_PER_SECOND,
                config.wavingLeaves ? 1 - this.snowy.value() : 0, config.wavingFoliage ? 1 : 0);
    }
    // --- Milestone #7 end ---

    /** @param turns how far along its daily path, starting at noon */
    private Vector3f onOrbit(float turns) {
        float angle = turns * Mth.TWO_PI;
        return new Vector3f(
                -Mth.sin(angle), Mth.cos(angle) * Mth.cos(ORBIT_TILT), -Mth.cos(angle) * Mth.sin(ORBIT_TILT));
    }

    /** The share of the day since sunrise, from the sun's angle above the horizon in turns. */
    private float timeOfDay(float sunAngle) {
        float shifted = Mth.frac(sunAngle - 1 / 30.0F);
        float linear = shifted < 13 / 30.0F ? shifted * 15 / 13 : shifted * 15 / 17 + 2 / 17.0F;
        float half = linear > 0.5F ? 1 : 0;
        float share = Mth.frac(linear * 2);
        float bend = half == 0 ? 0.3F : -0.1F;
        return (Mth.lerp(bend, share, Mth.smoothstep(share)) + half) * 0.5F;
    }

    /** Where the round shadow that makes the moon a crescent lies in the sky, or opposite to it. */
    private Vector3f moonCover(float skyAngle, float day, int phase) {
        float offset = phase == NEW_MOON ? 0 : phase > NEW_MOON ? -MOON_COVER_OFFSET : MOON_COVER_OFFSET;
        float covered = this.skyAngle(day - offset);
        return this.onOrbit(skyAngle + Mth.wrapDegrees((covered - this.skyAngle(day)) * 360) / 360);
    }

    /** The inverse of {@link #timeOfDay}, in turns since noon. */
    private float skyAngle(float day) {
        float share = Mth.frac(day - 0.25F);
        return share + (0.5F - Mth.cos(share * Mth.PI) * 0.5F - share) / 3;
    }

    private Vector3f followNether(ClientLevel level, LevelRenderState state, float seconds) {
        Vector3fc known = level.getBiome(state.cameraRenderState.blockPos).unwrapKey().map(NETHER_COLORS::get)
                .orElse(null);
        Vector3fc target = known != null ? known : NO_COLOR;
        var color = new Vector3f(
                this.netherColor[0].follow(target.x(), seconds), this.netherColor[1].follow(target.y(), seconds),
                this.netherColor[2].follow(target.z(), seconds));

        var fog = state.cameraRenderState.fogData.color;
        var usual = new Vector3f(fog.x, fog.y, fog.z);
        usual.mul(0.6F).add(new Vector3f(fog.x, fog.y, fog.z).add(1e-4F, 1e-4F, 1e-4F).normalize(0.2F));
        return usual.lerp(color, this.netherColorShare.follow(known != null ? 1 : 0, seconds));
    }

    private void writeCamera(ByteBuffer out, int offset, LevelRenderState state, @Nullable Entity viewer) {
        var camera = state.cameraRenderState;
        out.putFloat(offset, (float) Math.IEEEremainder(camera.pos.x, WORLD_PERIOD))
                .putFloat(offset + 4, (float) camera.pos.y)
                .putFloat(offset + 8, (float) Math.IEEEremainder(camera.pos.z, WORLD_PERIOD))
                .putFloat(offset + 12, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F);

        // Only the Overworld's sky has a color.
        Vector3fc sky = state.skyRenderState.skybox == Skybox.OVERWORLD ? state.skyRenderState.skyColor : NO_COLOR;
        sky.get(offset + 16, out);
        // Vanilla lets spectators see through lava and snow too.
        boolean seesThrough = viewer != null && viewer.isSpectator();
        out.putInt(offset + 28, switch (camera.fogType) {
            case WATER -> MEDIUM_WATER;
            case LAVA -> seesThrough ? MEDIUM_AIR : MEDIUM_LAVA;
            case POWDER_SNOW -> seesThrough ? MEDIUM_AIR : MEDIUM_POWDER_SNOW;
            case ATMOSPHERIC, NONE -> MEDIUM_AIR;
        });
        out.putFloat(offset + 32, camera.fogData.color.x)
                .putFloat(offset + 36, camera.fogData.color.y)
                .putFloat(offset + 40, camera.fogData.color.z);
    }

    /** Rises at once and fades slowly, so that the beams keep glowing for a moment. */
    private void writeEndFlash(ByteBuffer out, int offset, LevelRenderState state, float seconds) {
        var sky = state.skyRenderState;
        float intensity = sky.skybox == Skybox.END ? Math.min(sky.endFlashIntensity, 0.5F) * 2 : 0;
        float followed = this.endFlash.follow(intensity, seconds);

        Vec3.directionFromRotation(sky.endFlashXAngle, sky.endFlashYAngle).toVector3f().get(offset, out);
        out.putFloat(offset + 12, intensity > followed ? (float) Math.sqrt(intensity) : followed);
    }

    private void writeBiome(ByteBuffer out, int offset, ClientLevel level, LevelRenderState state, float seconds) {
        var position = state.cameraRenderState.blockPos;
        var biome = level.getBiome(position);
        Precipitation precipitation = this.precipitation(level, state);

        out.putFloat(offset, this.dry.follow(precipitation == Precipitation.NONE ? 1 : 0, seconds))
                .putFloat(offset + 4, this.snowy.follow(precipitation == Precipitation.SNOW ? 1 : 0, seconds))
                .putFloat(offset + 8, this.paleGarden.follow(biome.is(Biomes.PALE_GARDEN) ? 1 : 0, seconds))
                .putFloat(offset + 12, this.sulfurCaves.follow(biome.is(Biomes.SULFUR_CAVES) ? 1 : 0, seconds));
    }

    private void writeEffects(ByteBuffer out, int offset, @Nullable Entity viewer, float partialTicks) {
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
                darkness = darknessEffect.getBlendFactor(living, partialTicks);
            }
        }
        out.putFloat(offset, blindness).putFloat(offset + 4, darkness);
    }
}
