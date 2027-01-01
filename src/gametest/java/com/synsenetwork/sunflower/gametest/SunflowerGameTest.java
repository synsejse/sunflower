package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.InactivityFpsLimit;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Renders temporary worlds and saves screenshots to look at. Run it with -Psunflower.validation, or without that and
 * with -Psunflower.benchmark to only measure GPU times in the log. -Psunflower.scenes=skies,volumes leaves out all but
 * these {@link Scene}s.
 */
public class SunflowerGameTest implements FabricClientGameTest {
    private static final boolean BENCHMARK = Boolean.getBoolean("sunflower.benchmark");

    /**
     * What {@code sunflower.scenes} can name. The Nether and the End belong to both skies and volumes. Foliage needs
     * both worlds.
     */
    private enum Scene {
        TERRAIN, DISTANT_TERRAIN, LANDSCAPE, WARP, SKIES, DAY_PHASES, VOLUMES, CANOPY, CLOUDS, NIGHT_SKY,
        THUNDERSTORM, STAR_MOTION, POST, HDR, VIGNETTE, DIAGNOSTICS, TARGETS, PACING, NETHER, END, YARD, MOTION,
        MOTION_STABILITY, LIGHTS, HANDS, LIGHT_DENOISER, LIGHT_STABILITY, FILTERING, PORTALS_ENTITIES, MAPS,
        GREEDY_MESHING, WIREFRAME, MATERIALS, LAVA, WATER, WATERFALL, WAKES, WEATHER, FOLIAGE, CAMERA_EFFECTS,
        REFLECTIONS, LIGHT_BOUNCES, RESTIR_PT, PHOTO_MODE, REFERENCE, UPSCALING, FRAME_GENERATION, SHADER_PREPARATION
    }

    private static final Set<Scene> FOREST_SCENES = EnumSet.of(
            Scene.TERRAIN, Scene.DISTANT_TERRAIN, Scene.LANDSCAPE, Scene.WARP, Scene.SKIES, Scene.DAY_PHASES,
            Scene.VOLUMES, Scene.CANOPY, Scene.CLOUDS, Scene.NIGHT_SKY, Scene.THUNDERSTORM, Scene.STAR_MOTION,
            Scene.POST, Scene.HDR, Scene.VIGNETTE, Scene.DIAGNOSTICS, Scene.TARGETS, Scene.PACING, Scene.NETHER,
            Scene.END, Scene.FOLIAGE, Scene.CAMERA_EFFECTS, Scene.REFLECTIONS);
    private static final Set<Scene> FLAT_SCENES = EnumSet.of(
            Scene.YARD, Scene.MOTION, Scene.MOTION_STABILITY, Scene.LIGHTS, Scene.HANDS, Scene.LIGHT_DENOISER,
            Scene.LIGHT_STABILITY, Scene.FILTERING, Scene.PORTALS_ENTITIES, Scene.MAPS, Scene.GREEDY_MESHING,
            Scene.WIREFRAME, Scene.MATERIALS, Scene.LAVA, Scene.WATER, Scene.WATERFALL, Scene.WAKES, Scene.WEATHER,
            Scene.FOLIAGE, Scene.LIGHT_BOUNCES, Scene.RESTIR_PT, Scene.PHOTO_MODE, Scene.REFERENCE,
            Scene.UPSCALING, Scene.FRAME_GENERATION);
    private static final Set<Scene> SCENES = parseScenes(System.getProperty("sunflower.scenes", ""));
    /** Vanilla's slider calls this unlimited. */
    private static final int MAX_FPS = 260;
    /** In chunks. */
    private static final int RENDER_DISTANCE = 12;
    /** A river through woods and hills near spawn. */
    private static final String SEED = "-310887133661375858";

    /** All scenes if there are no names. */
    private static Set<Scene> parseScenes(String names) {
        if (names.isBlank()) {
            return EnumSet.allOf(Scene.class);
        }

        Set<Scene> scenes = EnumSet.noneOf(Scene.class);
        for (String name : names.split(",")) {
            scenes.add(Scene.valueOf(name.strip().toUpperCase(Locale.ROOT)));
        }
        if (scenes.contains(Scene.SKIES) || scenes.contains(Scene.VOLUMES)) {
            scenes.add(Scene.NETHER);
            scenes.add(Scene.END);
        }
        return scenes;
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        // Vanilla would soon draw ten frames per second, as nobody touches the keyboard.
        context.runOnClient(client -> {
            client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            client.options.framerateLimit().set(MAX_FPS);
            client.options.enableVsync().set(false);
        });

        if (!BENCHMARK && SCENES.contains(Scene.SHADER_PREPARATION)) {
            new ShaderPreparationScenes(context).titleScreen();
        }
        if (BENCHMARK || !Collections.disjoint(SCENES, FOREST_SCENES)) {
            this.forestWorld(context);
        }
        if (!BENCHMARK && !Collections.disjoint(SCENES, FLAT_SCENES)) {
            this.flatWorld(context);
        }
    }

    private void forestWorld(ClientGameTestContext context) {
        // Consistent settings would cap the render distance.
        try (TestSingleplayerContext world = context.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(settings -> settings.setSeed(SEED)).create()) {
            this.setRenderDistance(context);
            world.getServer().runCommand("gamerule advance_time false");
            world.getServer().runCommand("gamerule spawn_mobs false");
            // Vines would grow, ice melt and grass spread while the scenes stand.
            world.getServer().runCommand("gamerule random_tick_speed 0");
            world.getServer().runCommand("gamerule send_command_feedback false");
            world.getServer().runCommand("weather clear 1000000");
            if (BENCHMARK) {
                new Benchmark(context, world).benchmark();
                return;
            }

            if (SCENES.contains(Scene.TERRAIN)) {
                TerrainScenes group = new TerrainScenes(context, world);
                group.forest();
                group.lastBlockOutOfView();
            }
            if (SCENES.contains(Scene.DISTANT_TERRAIN)) {
                new DistantTerrainScenes(context, world).terrain();
            }
            if (SCENES.contains(Scene.LANDSCAPE)) {
                new LandscapeScenes(context, world).landscape();
            }
            if (SCENES.contains(Scene.WARP)) {
                new WarpScenes(context, world).frameWarp();
            }
            if (SCENES.contains(Scene.CAMERA_EFFECTS)) {
                new CameraEffectsScenes(context, world).forest();
            }
            if (SCENES.contains(Scene.SKIES)) {
                new SkyScenes(context, world).overworldSkies();
            }
            if (SCENES.contains(Scene.DAY_PHASES)) {
                new DayPhasesScenes(context, world).dayPhases();
            }
            if (SCENES.contains(Scene.VOLUMES)) {
                new VolumeScenes(context, world).overworldVolumes();
            }
            if (SCENES.contains(Scene.CANOPY)) {
                CanopyScenes group = new CanopyScenes(context, world);
                group.underLeaves();
                group.glowUnderRoof();
            }
            if (SCENES.contains(Scene.CLOUDS)) {
                new VolumeScenes(context, world).clouds();
            }
            if (SCENES.contains(Scene.NIGHT_SKY)) {
                new SkyScenes(context, world).nightSky();
            }
            if (SCENES.contains(Scene.THUNDERSTORM)) {
                new ThunderstormScenes(context, world).thunderstorm();
            }
            if (SCENES.contains(Scene.STAR_MOTION)) {
                new SkyScenes(context, world).starMotion();
            }
            if (SCENES.contains(Scene.HDR)) {
                new HdrScenes(context, world).output();
            }
            if (SCENES.contains(Scene.VIGNETTE)) {
                new VignetteScenes(context, world).corners();
            }
            if (SCENES.contains(Scene.DIAGNOSTICS)) {
                new PostScenes(context, world).diagnostics();
                new PostScenes(context, world).debugViews();
                new SettingsScenes(context, world).settings();
            }
            if (SCENES.contains(Scene.TARGETS)) {
                new PostScenes(context, world).optionalTargets();
            }
            if (SCENES.contains(Scene.PACING)) {
                new PostScenes(context, world).framePacing();
            }
            if (SCENES.contains(Scene.POST)) {
                new PostScenes(context, world).postProcessing();
            }
            if (SCENES.contains(Scene.NETHER) || SCENES.contains(Scene.END)) {
                new DimensionScenes(context, world)
                        .otherDimensions(SCENES.contains(Scene.NETHER), SCENES.contains(Scene.END));
            }
            if (SCENES.contains(Scene.FOLIAGE)) {
                new FoliageScenes(context, world).foliageForest();
            }
            if (SCENES.contains(Scene.REFLECTIONS)) {
                ReflectionScenes group = new ReflectionScenes(context, world);
                group.acrossPool();
                group.facingMirrors();
            }
        }
    }

    /** The same in both worlds, so that a picture shows as much of them whichever scenes come before it. */
    private void setRenderDistance(ClientGameTestContext context) {
        context.runOnClient(client -> {
            client.options.renderDistance().set(RENDER_DISTANCE);
            client.options.broadcastOptions();
        });
    }

    /** Comes right after the other world, whose scene must be gone. */
    private void flatWorld(ClientGameTestContext context) {
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.setRenderDistance(context);
            world.getServer().runCommand("gamerule random_tick_speed 0");
            world.getServer().runCommand("gamerule send_command_feedback false");
            new YardScenes(context, world).screenshot("second_world");
            if (SCENES.contains(Scene.YARD)) {
                YardScenes group = new YardScenes(context, world);
                group.yard();
                group.dynamicYard();
            }
            if (SCENES.contains(Scene.MOTION)) {
                new YardScenes(context, world).motion();
            }
            if (SCENES.contains(Scene.MOTION_STABILITY)) {
                MotionStabilityScenes group = new MotionStabilityScenes(context, world);
                group.reflections();
                group.lamps();
                group.movingPillar();
            }
            if (SCENES.contains(Scene.LIGHTS)) {
                LightScenes group = new LightScenes(context, world);
                group.exposedLights();
                group.coloredLights();
                group.lightMotion();
                group.hands();
            } else if (SCENES.contains(Scene.HANDS)) {
                new LightScenes(context, world).hands();
            }
            if (SCENES.contains(Scene.LIGHT_DENOISER)) {
                LightDenoiserScenes group = new LightDenoiserScenes(context, world);
                group.signalsOnTheirOwn();
                group.grassAgainstLight();
                group.separatedPlatforms();
            }
            if (SCENES.contains(Scene.LIGHT_STABILITY)) {
                LightStabilityScenes group = new LightStabilityScenes(context, world);
                group.underSkylights();
                group.amongLamps();
                group.leavesAtNoon();
            }
            if (SCENES.contains(Scene.LIGHT_BOUNCES)) {
                LightBounceScenes group = new LightBounceScenes(context, world);
                group.passage();
                group.sunlitCorner();
                group.shadedSides();
            }
            if (SCENES.contains(Scene.RESTIR_PT)) {
                new RestirPtScenes(context, world).sunlitHall();
            }
            if (SCENES.contains(Scene.PHOTO_MODE)) {
                new PhotoModeScenes(context, world).stillLife();
            }
            if (SCENES.contains(Scene.REFERENCE)) {
                new ReferenceScenes(context, world).pictures();
            }
            if (SCENES.contains(Scene.UPSCALING)) {
                new UpscalingScenes(context, world).details();
            }
            if (SCENES.contains(Scene.FRAME_GENERATION)) {
                new FrameGenerationScenes(context, world).movingCamera();
            }
            if (SCENES.contains(Scene.FILTERING)) {
                new FilteringScenes(context, world).filtering();
            }
            if (SCENES.contains(Scene.PORTALS_ENTITIES)) {
                PortalEntityScenes group = new PortalEntityScenes(context, world);
                group.portals();
                group.entityEffects();
                group.entityLights();
                group.dragonDeath();
                group.beacon();
                group.banners();
                group.flatAndInvisible();
                group.smokeInShade();
            }
            if (SCENES.contains(Scene.MAPS)) {
                new MapScenes(context, world).mapWall();
            }
            if (SCENES.contains(Scene.GREEDY_MESHING)) {
                GreedyMeshingScenes group = new GreedyMeshingScenes(context, world);
                group.wall();
                group.slabFloor();
                group.glassOverWater();
            }
            if (SCENES.contains(Scene.WIREFRAME)) {
                new WireframeScenes(context, world).triangles();
            }
            if (SCENES.contains(Scene.MATERIALS)) {
                MaterialScenes group = new MaterialScenes(context, world);
                group.materials();
                group.litByModel();
                group.puddles();
            }
            if (SCENES.contains(Scene.LAVA)) {
                new LavaScenes(context, world).lake();
            }
            if (SCENES.contains(Scene.WATER)) {
                WaterScenes group = new WaterScenes(context, world);
                group.waterAndGlass();
                group.brokenWindow();
                group.caustics();
                group.lampsOnWaterAndGlass();
                group.sunThroughWindows();
            }
            if (SCENES.contains(Scene.WATERFALL)) {
                new WaterfallScenes(context, world).cliff();
            }
            if (SCENES.contains(Scene.WAKES)) {
                new WakeScenes(context, world).pool();
            }
            if (SCENES.contains(Scene.WEATHER)) {
                new WeatherScenes(context, world).courtyard();
            }
            if (SCENES.contains(Scene.FOLIAGE)) {
                FoliageScenes group = new FoliageScenes(context, world);
                group.grassSides();
                group.foliageField();
                group.meadowPath();
                group.saplingsInWind();
            }
        }
    }
}
