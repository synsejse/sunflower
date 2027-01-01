package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.FoliageWind;
import com.synsenetwork.sunflower.client.data.Frame;
import com.synsenetwork.sunflower.client.data.Frame.Dimension;
import com.synsenetwork.sunflower.client.data.Frame.Medium;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.scene.material.TranslucentBlock;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biome.Precipitation;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * What {@code atmosphere.slang}, {@code fog.slang} and {@code volumetric_pass.slang} need to know about the world: the
 * time of day, the weather, and the air or water around the camera. The smoothing curves and delays come from
 * Complementary Shaders.
 */
public final class Atmosphere {
    /** Leans the path of sun and moon to the south, so that they are never overhead. */
    private static final float ORBIT_TILT = (float) Math.toRadians(-40);
    /**
     * Days start at sunrise. The moon lights the world in between these, when the sun has just set and nearly risen.
     */
    private static final float MOONLIGHT_START = 0.5325F;
    private static final float MOONLIGHT_END = 0.9675F;
    /** How far along its path, in days, what covers the moon lies beside it while it is neither full nor new. */
    private static final float MOON_COVER_OFFSET = 0.0055F;
    private static final int NEW_MOON = 4;
    private static final Vector3fc END_LIGHT_DIRECTION = new Vector3f(0, 1, 0);
    private static final Vector3fc NO_COLOR = new Vector3f();

    private static final int ANIMATION_PERIOD_TICKS = 72_000;
    private static final float TICKS_PER_SECOND = 20;
    /** After which everything that drifts with the time of day is back where it was. */
    private static final int DRIFT_PERIOD_TICKS = 40_000;
    private static final float MAX_LIGHT_LEVEL = 15;
    private static final int DAY_TICKS = 24_000;
    /** After which the stars and nebulae of a night come back. */
    private static final int NIGHT_SKY_PERIOD_DAYS = 100;
    /** Complementary starts here rather than at 0, where the nebulae hardly move. */
    private static final int NIGHT_SKY_FIRST_DAY = 5;
    /** The ground needs to be at least this wet for a rainbow, where 1 is after a long rain. */
    private static final float RAINBOW_MIN_WETNESS = 1 / 3.0F;
    private static final float RAINBOW_MAX = 0.85F;
    /**
     * World positions repeat after this many blocks, which keeps them exact in floats. Storm, smoke and waves have the
     * same period, so that no seam shows. Centered on 0, where the End's beams don't notice it.
     */
    private static final double WORLD_PERIOD = 64_000;
    /** After this many blocks the noise of clouds and their shadows repeats, so that they show no seam. */
    private static final double CLOUD_PERIOD = 25_000;
    /** After which clouds and their shadows have drifted back to where they were. */
    private static final int CLOUD_PERIOD_TICKS = 800_000;
    /** Complementary Shaders' clouds are five days ahead of the world. */
    private static final int CLOUD_START_TICKS = 120_000;
    /** How much the light on clouds changes by radian of the sun's way. Near the horizon it is about that. */
    private static final float LIGHT_CHANGE_PER_RADIAN = 4;
    /** How far the sun moves in a frame only if someone has set the clock or slept, in radians. */
    private static final float SUN_JUMP = 0.05F;
    /** A camera that moves further than this in a frame has been teleported. */
    public static final double TELEPORT_BLOCKS = 32;

    private final SmoothedValue rain = new SmoothedValue(0.3F, 0.3F);
    private final SmoothedValue thunder = new SmoothedValue(0.3F, 0.3F);
    private final Lightning lightning = new Lightning();
    private final SmoothedValue skyLight = new SmoothedValue(0.5F, 0.5F);
    private final SmoothedValue dry = new SmoothedValue(2, 1);
    private final SmoothedValue snowy = new SmoothedValue(2, 1);
    private final SmoothedValue paleGarden = new SmoothedValue(1.5F, 1.5F);
    private final SmoothedValue sulfurCaves = new SmoothedValue(1.5F, 1.5F);
    private final BiomeAir biomeAir = new BiomeAir();
    private final SmoothedValue endFlash = new SmoothedValue(0.1F, 1);
    private final SmoothedValue rainy = new SmoothedValue(2, 1);
    /** Dries like Iris' {@code wetness}, so that puddles outlast the rain by about 90 seconds. */
    private final SmoothedValue wetness = new SmoothedValue(10, 30);
    private final Vector3f nightVision = new Vector3f();
    private final LightshaftSense lightshafts = new LightshaftSense();
    /** {@code null} if the values above belong to another world. */
    private @Nullable Vec3 lastCamera;
    private long lastUpdateNs;
    /** Since the last frame, infinite if the values above have to catch up at once. */
    private float seconds;
    /** Whether the camera came here so suddenly that nobody knows the biome yet, as its chunk isn't there. */
    private boolean isArriving;
    private double lastCloudTicks;
    private Vector3f sun = new Vector3f();
    private float sunMovement;
    private Vector3fc lastSkyColor = NO_COLOR;
    private float rainFactor;
    private float weatherChange;

    /** Makes the next frame take on its surroundings at once, as after a change of world. */
    public void reset() {
        this.lastCamera = null;
    }

    /** Moves on what decides about the rest of the frame: the time, the sun, and the weather at the camera. */
    public void beginFrame(LevelRenderState state, Vec3 camera) {
        long now = System.nanoTime();
        boolean isSameWorld = this.lastCamera != null;
        boolean isNear = isSameWorld
                && this.lastCamera.distanceToSqr(camera) < TELEPORT_BLOCKS * TELEPORT_BLOCKS;
        float passed = (now - this.lastUpdateNs) * 1e-9F;
        this.isArriving |= !isNear;
        this.seconds = this.isArriving ? Float.POSITIVE_INFINITY : passed;
        this.lastCamera = camera;
        this.lastUpdateNs = now;

        Vector3f sun = this.onOrbit(state.skyRenderState.sunAngle / Mth.TWO_PI);
        this.sunMovement = sun.distance(this.sun);
        this.sun = sun;

        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        BlockPos position = state.cameraRenderState.blockPos;
        this.isArriving &= !level.getChunkSource().hasChunk(SectionPos.blockToSectionCoord(position.getX()),
                SectionPos.blockToSectionCoord(position.getZ()));

        float partialTicks = state.worldPartialTicks;
        float rain = level.getRainLevel(partialTicks);
        float lastRainFactor = this.rainFactor;
        // While the game is paused only the photo mode changes the weather, at once, and the ground doesn't dry.
        float weatherSeconds = minecraft.isPaused() ? Float.POSITIVE_INFINITY : this.seconds;
        this.rainFactor = this.rain.follow(rain, weatherSeconds);
        this.wetness.follow(rain, !isSameWorld ? Float.POSITIVE_INFINITY : minecraft.isPaused() ? 0 : passed);
        float lastThunder = this.thunder.value();
        // A wither darkens the world without any weather, and in every dimension.
        float darkness = minecraft.gameRenderer.bossOverlayWorldDarkening(partialTicks);
        boolean darkensStorms = SunflowerConfig.HANDLER.instance().thunderstorms;
        this.thunder.follow(darkensStorms ? Math.max(level.getThunderLevel(partialTicks), darkness) : darkness,
                weatherSeconds);
        this.lightning.beginFrame(level, camera, this.seconds);
        this.weatherChange = Math.max(this.lightning.change(), Math.max(
                Math.abs(this.rainFactor - lastRainFactor), Math.abs(this.thunder.value() - lastThunder)));
        this.snowy.follow(this.precipitation(state) == Precipitation.SNOW ? 1 : 0, this.seconds);
    }

    /** Whether someone has set the clock or slept since the last frame. */
    public boolean timeJumped() {
        return this.sunMovement > SUN_JUMP;
    }

    /** {@code frame.wetness} */
    public float wetness() {
        return this.wetness.value();
    }

    public void setWetness(float wetness) {
        this.wetness.follow(wetness, Float.POSITIVE_INFINITY);
    }

    /** What falls at the camera when it rains. */
    private Precipitation precipitation(LevelRenderState state) {
        ClientLevel level = Minecraft.getInstance().level;
        BlockPos position = state.cameraRenderState.blockPos;
        return level.getBiome(position).value().getPrecipitationAt(position, level.getSeaLevel());
    }

    /** Fills in what {@link Frame} says of the sky, the weather, the air and the camera's surroundings. */
    public void describe(Frame frame, LevelRenderState state, CameraView view, boolean volumetricLight) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Skybox skybox = state.skyRenderState.skybox;
        Camera camera = minecraft.gameRenderer.mainCamera();
        Entity viewer = camera.entity();
        float partialTicks = state.worldPartialTicks;
        float seconds = this.seconds;

        float skyAngle = state.skyRenderState.sunAngle / Mth.TWO_PI;
        Vector3f sun = this.sun;
        float day = this.timeOfDay(Mth.frac(skyAngle + 0.25F));
        boolean moonlit = day >= MOONLIGHT_START && day <= MOONLIGHT_END;
        Vector3fc usualLight = switch (skybox) {
            case OVERWORLD -> moonlit ? sun.negate(new Vector3f()) : sun;
            case END -> END_LIGHT_DIRECTION;
            case NONE -> sun;
        };
        frame.sunDirection = sun;
        frame.dimension = switch (skybox) {
            case OVERWORLD -> Dimension.OVERWORLD;
            case NONE -> Dimension.NETHER;
            case END -> Dimension.END;
        };
        frame.lightningOffset = this.lightning.offset();
        frame.lightningFlash = this.lightning.flash();
        frame.lightningLight = skybox == Skybox.OVERWORLD ? this.lightning.light() : 0;
        frame.sunVisibility = Math.clamp(sun.y + 0.0625F, 0, 0.125F) * 8;
        float settled = Mth.square(Math.abs(frame.sunVisibility - 0.5F) * 2);
        frame.lightDirection = frame.lightningLight > 0
                ? this.lightning.offset().normalize(new Vector3f()) : usualLight;
        frame.lightStrength = switch (skybox) {
            case OVERWORLD -> frame.lightningLight > 0 ? 1 : settled * settled;
            case NONE -> 0;
            case END -> 1;
        };
        float noon = Math.max(Mth.sin(day * Mth.TWO_PI), 0);
        frame.noonFactor = (float) Math.sqrt(noon);
        frame.nightFactor = Math.max(-Mth.sin(day * Mth.TWO_PI), 0);
        frame.sunFactor = sun.y < 0
                ? Math.clamp(sun.y + 0.375F, 0, 0.75F) / 0.75F
                : Math.clamp(sun.y + 0.03125F, 0, 0.0625F) / 0.0625F;
        frame.moonPhase = state.skyRenderState.moonPhase.index();
        frame.moonCoverDirection = this.moonCover(skyAngle, day, frame.moonPhase);

        Holder<Biome> biome = level.getBiome(state.cameraRenderState.blockPos);
        Precipitation precipitation = this.precipitation(state);
        boolean bossFog = minecraft.gui.hud.getBossOverlay().shouldCreateWorldFog();
        boolean fogOfAir = this.isFogOfAir(state, viewer);
        // Only the Overworld's sky has a color.
        Vector3fc skyColor = skybox == Skybox.OVERWORLD ? new Vector3f(state.skyRenderState.skyColor) : NO_COLOR;
        frame.vanillaSkyColor = skyColor;
        frame.rainStrength = level.getRainLevel(partialTicks);
        frame.rainFactor = this.rainFactor;
        frame.thunderFactor = this.thunder.value();
        frame.wetness = this.wetness.value();
        frame.lightshaftSense = !volumetricLight ? 0 : switch (skybox) {
            case OVERWORLD -> this.lightshafts.followCanopy(level, view, usualLight, seconds);
            case NONE -> 0;
            case END -> this.lightshafts.followDragonFight(bossFog, seconds);
        };
        this.describeCamera(frame, level, state, viewer, seconds);
        this.describeEndFlash(frame, state, seconds);
        this.describeBiome(frame, state, biome, precipitation, bossFog, fogOfAir);
        this.describeEffects(frame, state, viewer, bossFog && fogOfAir);

        double clockTicks = this.clockTicks(level, partialTicks);
        double nightSkyTicks = Mth.positiveModulo(clockTicks, (double) NIGHT_SKY_PERIOD_DAYS * DAY_TICKS)
                + NIGHT_SKY_FIRST_DAY * DAY_TICKS;
        frame.seconds = (state.gameTime % ANIMATION_PERIOD_TICKS + partialTicks) / TICKS_PER_SECOND;
        frame.driftSeconds = (float) (Mth.positiveModulo(clockTicks, DRIFT_PERIOD_TICKS) / TICKS_PER_SECOND);
        frame.nightSkySeconds = (float) (nightSkyTicks / TICKS_PER_SECOND);

        float rainy = this.rainy.follow(precipitation == Precipitation.RAIN ? 1 : 0, seconds);
        boolean rainbows = SunflowerConfig.HANDLER.instance().rainbows && skybox == Skybox.OVERWORLD;
        frame.rainbow = rainbows ? this.rainbow(sun.y, noon) * (1 - this.rainFactor) * rainy : 0;

        double cloudTicks = clockTicks + CLOUD_START_TICKS;
        frame.cloudSeconds = (float) (Mth.positiveModulo(cloudTicks, CLOUD_PERIOD_TICKS) / TICKS_PER_SECOND);
        frame.cloudSecondsPassed = (float) ((cloudTicks - this.lastCloudTicks) / TICKS_PER_SECOND);
        frame.cloudOriginX = (float) Math.IEEEremainder(view.camera().x, CLOUD_PERIOD);
        frame.cloudOriginZ = (float) Math.IEEEremainder(view.camera().z, CLOUD_PERIOD);
        // After someone has set the clock, vanilla fades the sky's color over a tick, while the sun may jump at once.
        frame.cloudLightChange = Math.max(this.weatherChange, Math.max(
                this.sunMovement * LIGHT_CHANGE_PER_RADIAN, skyColor.distance(this.lastSkyColor)));
        this.lastCloudTicks = cloudTicks;
        this.lastSkyColor = skyColor;
    }

    /** The Overworld's clock with the share of a tick that has passed since the last one, unless it stands still. */
    private double clockTicks(ClientLevel level, float partialTicks) {
        return level.registryAccess().get(WorldClocks.OVERWORLD)
                .map(definition -> level.clockManager().getInstance(definition))
                .map(clock -> clock.totalTicks() + clock.partialTick() + (double) (partialTicks * clock.rate()))
                .orElse(0.0);
    }

    /** How strong a rainbow would be without clouds. There is none at noon, when it would lie below the horizon. */
    private float rainbow(float sunHeight, float noon) {
        float strength = Math.clamp((sunHeight - 0.1F) / 0.15F, 0, 1);
        strength = Math.clamp(strength - Mth.square(Mth.square(noon)) * 8, 0, RAINBOW_MAX);

        float dryness = 1 - Math.max(this.wetness.value() - RAINBOW_MIN_WETNESS, 0) * 1.5F;
        return strength * (1 - Mth.square(Mth.square(dryness)));
    }

    /** What moves foliage in this frame. Snow weighs the leaves down. */
    public FoliageWind wind(LevelRenderState state, SunflowerConfig config) {
        return new FoliageWind(FoliageWind.waveCamera(state.cameraRenderState.pos),
                (state.gameTime % ANIMATION_PERIOD_TICKS + state.worldPartialTicks) / TICKS_PER_SECOND,
                config.wavingFoliage ? 1 - this.snowy.value() : 0, config.wavingFoliage ? 1 : 0);
    }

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

    private void describeCamera(Frame frame, ClientLevel level, LevelRenderState state, @Nullable Entity viewer,
                                float seconds) {
        CameraRenderState camera = state.cameraRenderState;
        frame.cameraWorldPosition = new Vec3(Math.IEEEremainder(camera.pos.x, WORLD_PERIOD), camera.pos.y,
                Math.IEEEremainder(camera.pos.z, WORLD_PERIOD));
        float skyLight = level.getBrightness(LightLayer.SKY, camera.blockPos) / MAX_LIGHT_LEVEL;
        frame.cameraSkyLight = this.skyLight.follow(skyLight, seconds);

        // Vanilla lets spectators see through lava and snow too.
        boolean seesThrough = viewer != null && viewer.isSpectator();
        frame.cameraMedium = switch (camera.fogType) {
            case WATER -> this.isInWater(level, camera.blockPos) ? Medium.WATER : Medium.OTHER_FLUID;
            case LAVA -> seesThrough ? Medium.AIR : Medium.LAVA;
            case POWDER_SNOW -> seesThrough ? Medium.AIR : Medium.POWDER_SNOW;
            case ATMOSPHERIC, NONE -> Medium.AIR;
        };

        FogData fog = camera.fogData;
        frame.vanillaFogColor = fog.color.xyz(new Vector3f());
        frame.environmentalFogStart = fog.environmentalStart;
        frame.environmentalFogScale = 1 / Math.max(fog.environmentalEnd - fog.environmentalStart, 1e-3F);
    }

    /** Not in a fluid that a mod has tagged as water, such as blood. Such a mod also gives vanilla a fog for it. */
    private boolean isInWater(ClientLevel level, BlockPos camera) {
        return TranslucentBlock.of(level.getFluidState(camera)) == TranslucentBlock.WATER;
    }

    /** Rises at once and fades slowly, so that the beams keep glowing for a moment. */
    private void describeEndFlash(Frame frame, LevelRenderState state, float seconds) {
        SkyRenderState sky = state.skyRenderState;
        float intensity = sky.skybox == Skybox.END ? Math.min(sky.endFlashIntensity, 0.5F) * 2 : 0;
        float followed = this.endFlash.follow(intensity, seconds);

        frame.endFlashDirection = Vec3.directionFromRotation(sky.endFlashXAngle, sky.endFlashYAngle);
        frame.endFlashIntensity = intensity > followed ? (float) Math.sqrt(intensity) : followed;
    }

    private void describeBiome(Frame frame, LevelRenderState state, Holder<Biome> biome, Precipitation precipitation,
                               boolean bossFog, boolean fogOfAir) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Camera camera = minecraft.gameRenderer.mainCamera();
        FogData fog = state.cameraRenderState.fogData;
        float seconds = this.seconds;
        Vector3fc fogColor = camera.attributeProbe()
                .getValue(EnvironmentAttributes.FOG_COLOR, state.worldPartialTicks);
        frame.biomeColor = switch (state.skyRenderState.skybox) {
            case OVERWORLD -> this.biomeAir.followOverworld(level, biome, seconds);
            case NONE -> this.biomeAir.followNether(biome, fogColor, seconds);
            case END -> this.biomeAir.followEnd(
                    biome, fogColor, fogOfAir ? fog.color.xyz(new Vector3f()) : fogColor, seconds);
        };
        frame.biomeFogDensity = switch (state.skyRenderState.skybox) {
            case OVERWORLD -> this.biomeAir.followDensity(level, biome, seconds);
            case NONE -> 0;
            case END -> !fogOfAir || bossFog ? this.biomeAir.lastDensity()
                    : this.biomeAir.followEndDensity(level, biome, fog, this.vanillaFogEnd(minecraft, camera), seconds);
        };
        frame.endLightGrey = this.biomeAir.endLightGrey();
        frame.waterColor = ARGB.vector3fFromRGB24(
                BiomeColors.getAverageWaterColor(level, state.cameraRenderState.blockPos));

        frame.inDry = this.dry.follow(precipitation == Precipitation.NONE ? 1 : 0, seconds);
        frame.inSnowy = this.snowy.value();
        frame.inPaleGarden = this.paleGarden.follow(biome.is(Biomes.PALE_GARDEN) ? 1 : 0, seconds);
        frame.inSulfurCaves = this.sulfurCaves.follow(biome.is(Biomes.SULFUR_CAVES) ? 1 : 0, seconds);
    }

    /** After how many blocks vanilla's fog hides everything, if no mod changes that and the loaded chunks end later. */
    private float vanillaFogEnd(Minecraft minecraft, Camera camera) {
        // From the probe that the fog takes it from, which for a tick knows nothing of a dimension just entered.
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        float end = camera.attributeProbe().getValue(EnvironmentAttributes.FOG_END_DISTANCE, partialTick);
        return Math.min(end, minecraft.options.getEffectiveRenderDistance() * SectionPos.SECTION_SIZE);
    }

    /** Whether it is the air that sets the distances of vanilla's fog, rather than a fluid or an effect. */
    private boolean isFogOfAir(LevelRenderState state, @Nullable Entity viewer) {
        FogType medium = state.cameraRenderState.fogType;
        boolean isImpaired = viewer instanceof LivingEntity living
                && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS));
        return !isImpaired && (medium == FogType.NONE || medium == FogType.ATMOSPHERIC);
    }

    private void describeEffects(Frame frame, LevelRenderState state, @Nullable Entity viewer, boolean bossFog) {
        Minecraft minecraft = Minecraft.getInstance();
        LightmapRenderState lightmap = minecraft.gameRenderer.gameRenderState().lightmapRenderState;
        frame.nightVision = this.nightVision.set(lightmap.nightVisionColor).mul(lightmap.nightVisionEffectIntensity);
        frame.screenBrightness = Math.clamp(minecraft.options.gamma().get().floatValue(), 0, 1);
        frame.bossFog = bossFog;

        float blindness = 0;
        float darkness = 0;
        if (viewer instanceof LivingEntity living) {
            MobEffectInstance blindnessEffect = living.getEffect(MobEffects.BLINDNESS);
            if (blindnessEffect != null) {
                blindness = blindnessEffect.isInfiniteDuration()
                        ? 1 : Math.min(blindnessEffect.getDuration() / TICKS_PER_SECOND, 1);
            }
            MobEffectInstance darknessEffect = living.getEffect(MobEffects.DARKNESS);
            if (darknessEffect != null) {
                darkness = darknessEffect.getBlendFactor(living, state.worldPartialTicks);
            }
        }
        frame.blindness = blindness;
        frame.darkness = darkness;
    }
}
