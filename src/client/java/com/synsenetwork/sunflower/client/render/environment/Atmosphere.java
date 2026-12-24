package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageWind;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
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
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * What {@code atmosphere.slang}, {@code fog.slang} and {@code volumetric_pass.slang} need to know about the world: the
 * time of day, the weather, and the air or water around the camera. The smoothing curves and delays come from
 * Complementary Shaders.
 */
public final class Atmosphere {
    // Dimension in frame.slang.
    private static final int DIMENSION_OVERWORLD = 0;
    private static final int DIMENSION_NETHER = 1;
    private static final int DIMENSION_END = 2;
    // Medium in frame.slang.
    private static final int MEDIUM_AIR = 0;
    private static final int MEDIUM_WATER = 1;
    private static final int MEDIUM_LAVA = 2;
    private static final int MEDIUM_POWDER_SNOW = 3;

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

    /** Gamma-encoded. */
    private static final Map<ResourceKey<Biome>, Vector3fc> NETHER_COLORS = Map.of(
            Biomes.NETHER_WASTES, new Vector3f(0.4F, 0.14F, 0.06F),
            Biomes.CRIMSON_FOREST, new Vector3f(0.36F, 0.07F, 0.05F),
            Biomes.WARPED_FOREST, new Vector3f(0.18F, 0.1F, 0.25F),
            Biomes.BASALT_DELTAS, new Vector3f(0.25F, 0.235F, 0.23F),
            Biomes.SOUL_SAND_VALLEY, new Vector3f(0.1F, 0.24F, 0.24F));
    private static final Vector3fc NO_COLOR = new Vector3f();
    /**
     * How far the fog of a biome that isn't in the list is washed out to grey. Mods have fogs without any green, which
     * would leave the whole picture in one glaring color, while none of the colors above goes without a channel.
     */
    private static final float NETHER_COLOR_GREY = 0.15F;
    /** The brightest channel of the darkest fog that isn't meant to be black, gamma-encoded. */
    private static final float DARKEST_FOG = 0.05F;
    /** Of the End's light, gamma-encoded. */
    private static final Vector3fc END_COLOR = new Vector3f(0.68F, 0.51F, 1.07F);
    /** How far the fog of a biome with its own is washed out to grey, as nothing but that light falls on the ground. */
    private static final float END_COLOR_GREY = 0.35F;
    private static final Vector3fc LUMINANCE = new Vector3f(0.2126F, 0.7152F, 0.0722F);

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
    private final SmoothedValue[] netherColor = {
            new SmoothedValue(1.5F, 1.5F), new SmoothedValue(1.5F, 1.5F), new SmoothedValue(1.5F, 1.5F)};
    /** How much of the Nether's color is that of a biome with its own. */
    private final SmoothedValue netherColorShare = new SmoothedValue(1.5F, 1.5F);
    /** The same for the End's color. */
    private final SmoothedValue endColorShare = new SmoothedValue(1.5F, 1.5F);
    private final SmoothedValue endFlash = new SmoothedValue(0.1F, 1);
    private final SmoothedValue rainy = new SmoothedValue(2, 1);
    /** Takes as long to dry as Iris' {@code wetness}. */
    private final SmoothedValue wetness = new SmoothedValue(30, 30);
    private final Vector3f nightVision = new Vector3f();
    private final LightshaftSense lightshafts = new LightshaftSense();
    /** {@code null} if the values above belong to another world. */
    private @Nullable Vec3 lastCamera;
    private long lastUpdateNs;
    /** Since the last frame, infinite if the values above have to catch up at once. */
    private float seconds;
    /** The same for those that stay as they are when the camera is teleported within the world. */
    private float worldSeconds;
    private long lastCloudTicks;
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
        this.seconds = isNear ? passed : Float.POSITIVE_INFINITY;
        this.worldSeconds = isSameWorld ? passed : Float.POSITIVE_INFINITY;
        this.lastCamera = camera;
        this.lastUpdateNs = now;

        Vector3f sun = this.onOrbit(state.skyRenderState.sunAngle / Mth.TWO_PI);
        this.sunMovement = sun.distance(this.sun);
        this.sun = sun;

        ClientLevel level = Minecraft.getInstance().level;
        float partialTicks = state.worldPartialTicks;
        float lastRainFactor = this.rainFactor;
        this.rainFactor = this.rain.follow(level.getRainLevel(partialTicks), this.seconds);
        float lastThunder = this.thunder.value();
        // A wither darkens the world without any weather, and in every dimension.
        float darkness = Minecraft.getInstance().gameRenderer.bossOverlayWorldDarkening(partialTicks);
        boolean darkensStorms = SunflowerConfig.HANDLER.instance().thunderstorms;
        this.thunder.follow(darkensStorms ? Math.max(level.getThunderLevel(partialTicks), darkness) : darkness,
                this.seconds);
        this.lightning.beginFrame(level, camera, this.seconds);
        this.weatherChange = Math.max(this.lightning.change(), Math.max(
                Math.abs(this.rainFactor - lastRainFactor), Math.abs(this.thunder.value() - lastThunder)));
        this.snowy.follow(this.precipitation(state) == Precipitation.SNOW ? 1 : 0, this.seconds);
    }

    /** Whether someone has set the clock or slept since the last frame. */
    public boolean timeJumped() {
        return this.sunMovement > SUN_JUMP;
    }

    /** {@code frame.rainFactor} */
    public float rainFactor() {
        return this.rainFactor;
    }

    /** What falls at the camera when it rains. */
    private Precipitation precipitation(LevelRenderState state) {
        ClientLevel level = Minecraft.getInstance().level;
        BlockPos position = state.cameraRenderState.blockPos;
        return level.getBiome(position).value().getPrecipitationAt(position, level.getSeaLevel());
    }

    /** Writes the members of {@code Frame} from {@code sunDirection} to {@code cloudLightChange}. */
    public void write(Std140Writer out, LevelRenderState state, CameraView view, int renderDistanceBlocks,
                      boolean volumetricLight) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Skybox skybox = state.skyRenderState.skybox;
        Entity viewer = minecraft.gameRenderer.mainCamera().entity();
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
        float lightningLight = skybox == Skybox.OVERWORLD ? this.lightning.light() : 0;
        Vector3fc light = lightningLight > 0 ? this.lightning.offset().normalize(new Vector3f()) : usualLight;
        float sunVisibility = Math.clamp(sun.y + 0.0625F, 0, 0.125F) * 8;
        float settled = Mth.square(Math.abs(sunVisibility - 0.5F) * 2);
        out.put(sun).put(switch (skybox) {
            case OVERWORLD -> DIMENSION_OVERWORLD;
            case NONE -> DIMENSION_NETHER;
            case END -> DIMENSION_END;
        });
        out.put(light).put(switch (skybox) {
            case OVERWORLD -> lightningLight > 0 ? 1 : settled * settled;
            case NONE -> 0F;
            case END -> 1F;
        });

        float rain = level.getRainLevel(partialTicks);
        Holder<Biome> biome = level.getBiome(state.cameraRenderState.blockPos);
        Precipitation precipitation = this.precipitation(state);
        out.put(switch (skybox) {
            case OVERWORLD -> NO_COLOR;
            case NONE -> this.followNether(biome, state, seconds);
            case END -> this.followEnd(biome, state, seconds);
        }).put(this.rainFactor);

        // Only the Overworld's sky has a color.
        Vector3fc skyColor = skybox == Skybox.OVERWORLD ? new Vector3f(state.skyRenderState.skyColor) : NO_COLOR;
        this.writeCamera(out, level, state, skyColor, viewer, seconds, renderDistanceBlocks);
        this.writeEndFlash(out, state, seconds);
        out.put(this.lightning.offset()).put(this.lightning.flash());
        boolean bossFog = minecraft.gui.hud.getBossOverlay().shouldCreateWorldFog();
        int moonPhase = state.skyRenderState.moonPhase.index();
        out.put(this.moonCover(skyAngle, day, moonPhase)).put(!volumetricLight ? 0F : switch (skybox) {
            case OVERWORLD -> this.lightshafts.followCanopy(level, view, usualLight, seconds);
            case NONE -> 0F;
            case END -> this.lightshafts.followDragonFight(bossFog, seconds);
        });

        out.put(rain)
                .put(this.thunder.value())
                .put(lightningLight)
                .put(moonPhase)
                .put((state.gameTime % ANIMATION_PERIOD_TICKS + partialTicks) / TICKS_PER_SECOND)
                .put(level.getOverworldClockTime() % DRIFT_PERIOD_TICKS / TICKS_PER_SECOND);

        float noon = Math.max(Mth.sin(day * Mth.TWO_PI), 0);
        float sunFactor = sun.y < 0
                ? Math.clamp(sun.y + 0.375F, 0, 0.75F) / 0.75F
                : Math.clamp(sun.y + 0.03125F, 0, 0.0625F) / 0.0625F;
        out.put((float) Math.sqrt(noon))
                .put(Math.max(-Mth.sin(day * Mth.TWO_PI), 0))
                .put(sunFactor)
                .put(sunVisibility);

        this.writeBiome(out, biome, precipitation, seconds);
        this.writeEffects(out, state, viewer, bossFog);

        float wetness = this.wetness.follow(rain, this.worldSeconds);
        float rainy = this.rainy.follow(precipitation == Precipitation.RAIN ? 1 : 0, seconds);
        boolean rainbows = SunflowerConfig.HANDLER.instance().rainbows && skybox == Skybox.OVERWORLD;
        long nightSkyTicks = level.getOverworldClockTime() % (NIGHT_SKY_PERIOD_DAYS * DAY_TICKS)
                + NIGHT_SKY_FIRST_DAY * DAY_TICKS;
        out.put(nightSkyTicks / TICKS_PER_SECOND)
                .put(rainbows ? this.rainbow(sun.y, noon, wetness) * (1 - this.rainFactor) * rainy : 0F);

        // After someone has set the clock, vanilla fades the sky's color over a tick, while the sun may jump at once.
        float lightChange = Math.max(this.weatherChange, Math.max(
                this.sunMovement * LIGHT_CHANGE_PER_RADIAN, skyColor.distance(this.lastSkyColor)));
        long cloudTicks = level.getOverworldClockTime() + CLOUD_START_TICKS;
        out.put(Math.floorMod(cloudTicks, CLOUD_PERIOD_TICKS) / TICKS_PER_SECOND)
                .put((float) Math.IEEEremainder(view.camera().x, CLOUD_PERIOD),
                        (float) Math.IEEEremainder(view.camera().z, CLOUD_PERIOD))
                .put((cloudTicks - this.lastCloudTicks) / TICKS_PER_SECOND)
                .put(lightChange);
        this.lastCloudTicks = cloudTicks;
        this.lastSkyColor = skyColor;
    }

    /** How strong a rainbow would be without clouds. There is none at noon, when it would lie below the horizon. */
    private float rainbow(float sunHeight, float noon, float wetness) {
        float strength = Math.clamp((sunHeight - 0.1F) / 0.15F, 0, 1);
        strength = Math.clamp(strength - Mth.square(Mth.square(noon)) * 8, 0, RAINBOW_MAX);

        float dryness = 1 - Math.max(wetness - RAINBOW_MIN_WETNESS, 0) * 1.5F;
        return strength * (1 - Mth.square(Mth.square(dryness)));
    }

    /** What moves foliage in this frame. Snow weighs the leaves down. */
    public FoliageWind wind(LevelRenderState state, SunflowerConfig config) {
        return new FoliageWind(FoliageWind.waveCamera(state.cameraRenderState.pos),
                (state.gameTime % ANIMATION_PERIOD_TICKS + state.worldPartialTicks) / TICKS_PER_SECOND,
                config.wavingLeaves ? 1 - this.snowy.value() : 0, config.wavingFoliage ? 1 : 0);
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

    private Vector3f followNether(Holder<Biome> biome, LevelRenderState state, float seconds) {
        Vector3fc known = biome.unwrapKey().map(NETHER_COLORS::get)
                .orElse(null);
        Vector3fc target = known != null ? known : NO_COLOR;
        Vector3f color = new Vector3f(
                this.netherColor[0].follow(target.x(), seconds), this.netherColor[1].follow(target.y(), seconds),
                this.netherColor[2].follow(target.z(), seconds));

        Vector4f fog = state.cameraRenderState.fogData.color;
        Vector3f usual = new Vector3f(fog.x, fog.y, fog.z);
        float brightest = usual.get(usual.maxComponent());
        if (brightest > 0) {
            // Vanilla's fogs are too dark to light the Nether, but a black one is meant to be dark.
            usual.mul(0.6F + 0.2F * Math.min(brightest / DARKEST_FOG, 1) / usual.length());
            usual.lerp(new Vector3f(usual.get(usual.maxComponent())), NETHER_COLOR_GREY);
        }
        return usual.lerp(color, this.netherColorShare.follow(known != null ? 1 : 0, seconds));
    }

    /** Vanilla's biomes have none of their own, but those of mods set the mood with the color of their fog. */
    private Vector3f followEnd(Holder<Biome> biome, LevelRenderState state, float seconds) {
        Vector4f fog = state.cameraRenderState.fogData.color;
        Vector3f own = new Vector3f(fog.x, fog.y, fog.z);
        float brightest = own.get(own.maxComponent());
        boolean hasOwn = biome.value().getAttributes().contains(EnvironmentAttributes.FOG_COLOR);
        float share = this.endColorShare.follow(hasOwn ? 1 : 0, seconds) * Math.min(brightest / DARKEST_FOG, 1);
        if (share <= 0) {
            return new Vector3f(END_COLOR);
        }

        own.div(brightest).lerp(new Vector3f(1), END_COLOR_GREY);
        // As bright as in other biomes, with a square to decode the colors.
        own.mul((float) Math.sqrt(END_COLOR.mul(END_COLOR, new Vector3f()).dot(LUMINANCE)
                / own.mul(own, new Vector3f()).dot(LUMINANCE)));
        return own.lerp(END_COLOR, 1 - share);
    }

    private void writeCamera(Std140Writer out, ClientLevel level, LevelRenderState state, Vector3fc skyColor,
                             @Nullable Entity viewer, float seconds, int renderDistanceBlocks) {
        CameraRenderState camera = state.cameraRenderState;
        out.put(new Vec3(Math.IEEEremainder(camera.pos.x, WORLD_PERIOD), camera.pos.y,
                        Math.IEEEremainder(camera.pos.z, WORLD_PERIOD)))
                .put((float) renderDistanceBlocks);

        // Vanilla lets spectators see through lava and snow too.
        boolean seesThrough = viewer != null && viewer.isSpectator();
        out.put(skyColor).put(switch (camera.fogType) {
            case WATER -> MEDIUM_WATER;
            case LAVA -> seesThrough ? MEDIUM_AIR : MEDIUM_LAVA;
            case POWDER_SNOW -> seesThrough ? MEDIUM_AIR : MEDIUM_POWDER_SNOW;
            case ATMOSPHERIC, NONE -> MEDIUM_AIR;
        });

        Vector4f fog = camera.fogData.color;
        float skyLight = level.getBrightness(LightLayer.SKY, camera.blockPos) / MAX_LIGHT_LEVEL;
        out.put(new Vector3f(fog.x, fog.y, fog.z)).put(this.skyLight.follow(skyLight, seconds));
    }

    /** Rises at once and fades slowly, so that the beams keep glowing for a moment. */
    private void writeEndFlash(Std140Writer out, LevelRenderState state, float seconds) {
        SkyRenderState sky = state.skyRenderState;
        float intensity = sky.skybox == Skybox.END ? Math.min(sky.endFlashIntensity, 0.5F) * 2 : 0;
        float followed = this.endFlash.follow(intensity, seconds);

        out.put(Vec3.directionFromRotation(sky.endFlashXAngle, sky.endFlashYAngle))
                .put(intensity > followed ? (float) Math.sqrt(intensity) : followed);
    }

    private void writeBiome(Std140Writer out, Holder<Biome> biome, Precipitation precipitation, float seconds) {
        out.put(this.dry.follow(precipitation == Precipitation.NONE ? 1 : 0, seconds))
                .put(this.snowy.value())
                .put(this.paleGarden.follow(biome.is(Biomes.PALE_GARDEN) ? 1 : 0, seconds))
                .put(this.sulfurCaves.follow(biome.is(Biomes.SULFUR_CAVES) ? 1 : 0, seconds));
    }

    private void writeEffects(Std140Writer out, LevelRenderState state, @Nullable Entity viewer, boolean bossFog) {
        Minecraft minecraft = Minecraft.getInstance();
        LightmapRenderState lightmap = minecraft.gameRenderer.gameRenderState().lightmapRenderState;
        out.put(this.nightVision.set(lightmap.nightVisionColor).mul(lightmap.nightVisionEffectIntensity));

        // Only vanilla's atmospheric fog environment takes its distances from the boss overlay.
        FogType medium = state.cameraRenderState.fogType;
        boolean inAir = medium == FogType.NONE || medium == FogType.ATMOSPHERIC;
        boolean usesBossFog = bossFog && inAir;
        float blindness = 0;
        float darkness = 0;
        if (viewer instanceof LivingEntity living) {
            MobEffectInstance blindnessEffect = living.getEffect(MobEffects.BLINDNESS);
            if (blindnessEffect != null) {
                usesBossFog = false;
                blindness = blindnessEffect.isInfiniteDuration()
                        ? 1 : Math.min(blindnessEffect.getDuration() / TICKS_PER_SECOND, 1);
            }
            MobEffectInstance darknessEffect = living.getEffect(MobEffects.DARKNESS);
            if (darknessEffect != null) {
                usesBossFog = false;
                darkness = darknessEffect.getBlendFactor(living, state.worldPartialTicks);
            }
        }
        out.put(usesBossFog ? 1 : 0)
                .put(Math.clamp(minecraft.options.gamma().get().floatValue(), 0, 1))
                .put(blindness).put(darkness);

        FogData fog = state.cameraRenderState.fogData;
        out.put(fog.environmentalStart)
                .put(1 / Math.max(fog.environmentalEnd - fog.environmentalStart, 1e-3F));
    }
}
