package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.util.Locale;

/** What hangs in the air. */
final class VolumeScenes extends SceneGroup {
    private static final int FLIGHT_TICKS = 20;

    VolumeScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Lightshafts, smoke, haze and the glow around lights at all times of day, in rain, under water and in a cave. */
    void overworldVolumes() {
        this.run("gamemode spectator @a");
        this.toggleHud();

        String underTrees = "62 78 40 -97 -4";
        this.goTo(SUNRISE + 300, underTrees, 400);
        this.screenshot("fog_sunrise_shafts");
        this.configure(config -> config.lightshaftSmoke = false);
        this.screenshot("fog_sunrise_no_smoke");
        this.configure(config -> config.volumetricLight = false);
        this.screenshot("fog_sunrise_no_volumetrics");
        this.configure(config -> config.fog = false);
        this.screenshot("fog_sunrise_nothing");
        this.configure(config -> {
            config.fog = true;
            config.volumetricLight = true;
            config.lightshaftSmoke = true;
            config.debugView = DebugView.VOLUMETRICS;
        });
        this.screenshot("fog_sunrise_debug");
        this.configure(config -> config.debugView = DebugView.NONE);

        this.goTo(GOLDEN_HOUR - 250, "120 95 40 83 4", 100);
        this.screenshot("fog_golden_hour_forest");
        this.goTo(NOON, "14.823 87 58.499 -72.3 10", 60);
        this.screenshot("fog_noon");
        this.goTo(NOON, underTrees, 40);
        this.screenshot("fog_noon_shafts");
        this.goTo(NIGHT - 3000, underTrees, 40);
        this.screenshot("fog_night_shafts");
        this.goTo(NOON, "24 60 61 0 -25", 40);
        this.screenshot("fog_under_water");

        this.run("weather rain 1000000");
        this.goTo(MORNING, "14.823 87 58.499 -72.3 10", 120);
        this.screenshot("fog_rain");
        this.goTo(MORNING, underTrees, 40);
        this.screenshot("fog_rain_shafts");
        this.run("weather clear 1000000");

        // Only the camera's own biome counts.
        this.run("fillbiome 54 70 32 70 86 48 minecraft:pale_garden");
        this.goTo(NIGHT - 3000, underTrees, 60);
        this.screenshot("fog_pale_garden_night");

        // The river is shallow, so this makes it deep.
        this.run("fill 10 36 50 50 62 78 water");
        this.goTo(NOON, "30 42 54 10 -12", 140);
        this.screenshot("fog_deep_water");
        this.configure(config -> config.volumetricLight = false);
        this.screenshot("fog_deep_water_no_beams");
        this.configure(config -> config.volumetricLight = true);

        // A cave 110 blocks long, lit in front only.
        this.run("tp @a 60 20 60");
        this.context.waitTicks(40);
        this.run("fill 10 12 54 119 23 70 deepslate hollow");
        this.run("fill 11 13 55 118 22 69 cave_air");
        this.run("setblock 22 13 58 torch");
        this.run("setblock 30 21 64 chain");
        this.run("setblock 30 20 64 soul_lantern[hanging=true]");
        this.run("fill 36 12 57 41 12 61 lava");
        this.run("setblock 46 18 69 glowstone");
        this.run("setblock 54 13 60 sea_lantern");
        this.run("fill 26 13 60 26 22 60 deepslate_bricks");
        this.run("fill 70 13 62 72 22 64 deepslate_bricks");
        this.goTo(NOON, "13 17 62 -90 4", 100);
        this.screenshot("fog_cave");
        this.configure(config -> config.debugView = DebugView.VOLUMETRICS);
        this.screenshot("fog_cave_debug");
        this.configure(config -> config.denoiseVolumetrics = false);
        this.screenshot("fog_cave_debug_noisy");
        this.configure(config -> {
            config.denoiseVolumetrics = true;
            config.debugView = DebugView.NONE;
            config.coloredLightFog = false;
        });
        this.screenshot("fog_cave_no_glow");
        this.configure(config -> config.fog = false);
        this.screenshot("fog_cave_nothing");
        this.configure(config -> {
            config.coloredLightFog = true;
            config.fog = true;
        });
        this.reloadShaders();
        this.screenshot("fog_cave_reloaded");

        this.run("gamemode creative @a");
        this.run("effect give @a darkness 20 0 true");
        this.goTo(NOON, "13 13 62 -90 4", 60);
        this.screenshot("fog_darkness");
        this.run("effect clear @a");
        this.run("fill 12 13 60 16 16 64 powder_snow");
        this.context.waitTicks(10);
        this.screenshot("fog_powder_snow");
        this.run("fill 12 13 60 16 16 64 cave_air");
        this.run("gamemode spectator @a");
        this.toggleHud();
    }

    /** Clouds through a day and in bad weather, from below, above and among them, in reflections, and their shadows. */
    void clouds() {
        this.run("gamemode spectator @a");
        this.toggleHud();

        String overForest = "14.823 87 58.499 -72.3 -12";
        String towardsSunset = "14.823 135 58.499 90 -8";
        this.goTo(NOON, overForest, 400);
        this.screenshot("clouds_noon");
        this.configure(config -> config.clouds = false);
        this.screenshot("clouds_noon_off");
        this.configure(config -> config.clouds = true);
        this.goTo(NOON, "14.823 100 58.499 0 -40", 20);
        this.screenshot("clouds_noon_sun");
        this.goTo(MORNING, "14.823 100 58.499 -90 -20", 20);
        this.screenshot("clouds_morning");
        this.goTo(SUNRISE, "14.823 135 58.499 -90 -8", 20);
        this.screenshot("clouds_sunrise");
        this.goTo(GOLDEN_HOUR, towardsSunset, 20);
        this.screenshot("clouds_golden_hour");
        this.goTo(SUNSET, towardsSunset, 10);
        this.screenshot("clouds_sunset");
        this.goTo(NIGHT, "14.823 100 58.499 0 -25", 20);
        this.screenshot("clouds_night_moon");

        // A tower stands in for a mountain: it hides what is behind it and vanishes in what is before it.
        this.run("fill 60 100 80 67 240 87 stone");
        this.goTo(NOON, "14.823 110 58.499 -62 -40", 40);
        this.screenshot("clouds_behind_tower");
        this.goTo(NOON, "14.823 192 58.499 -62 0", 20);
        this.screenshot("clouds_inside");
        this.goTo(NOON, "14.823 290 58.499 -62 25", 20);
        this.screenshot("clouds_above");
        this.goTo(GOLDEN_HOUR, "14.823 230 58.499 90 5", 20);
        this.screenshot("clouds_above_golden_hour");
        this.run("fill 60 100 80 67 240 87 air");

        this.configure(config -> config.defaultRoughness = 0.05f);
        this.goTo(NOON, "14.823 87 58.499 -72.3 23", 40);
        this.screenshot("clouds_reflected");
        this.configure(config -> config.debugView = DebugView.SPECULAR_GI);
        this.screenshot("clouds_reflected_debug");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.defaultRoughness = new SunflowerConfig().defaultRoughness;
            config.cloudShadows = true;
        });
        this.goTo(NOON, "14.823 150 58.499 -72.3 35", 20);
        this.screenshot("clouds_shadows");
        this.configure(config -> config.debugView = DebugView.SUN_SHADOW);
        this.screenshot("clouds_shadows_debug");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.cloudShadows = false;
            config.cloudAltitude = 128;
        });
        this.goTo(NOON, overForest, 20);
        this.screenshot("clouds_low_altitude");
        this.configure(config -> config.cloudAltitude = new SunflowerConfig().cloudAltitude);

        // Each time, the second picture shows what the first one should look like.
        this.goTo(NOON, "62 78 40 -97 -35", 40);
        this.flyThroughClouds("clouds_moving_leaves", 62, 78, 40, -97, -35);
        this.goTo(NOON, "14.823 170 58.499 -62 10", 40);
        this.flyThroughClouds("clouds_moving_inside", 14.823, 170, 58.499, -62, 10);

        // Weather takes 100 ticks to come and go.
        this.run("weather rain 1000000");
        this.goTo(NOON, overForest, 120);
        this.screenshot("clouds_rain");
        this.goTo(GOLDEN_HOUR, towardsSunset, 20);
        this.screenshot("clouds_rain_golden_hour");
        this.goTo(NOON, "14.823 290 58.499 -62 25", 20);
        this.screenshot("clouds_rain_above");
        this.run("weather thunder 1000000");
        this.goTo(NOON, overForest, 120);
        this.screenshot("clouds_thunder");
        this.run("weather clear 1000000");
        this.context.waitTicks(120);
        this.toggleHud();
    }

    /** Rises, moves sideways and turns while the clouds drift, and takes pictures right at the end and a while after. */
    private void flyThroughClouds(String name, double x, double y, double z, float yaw, float pitch) {
        this.run("gamerule advance_time true");
        for (int tick = 1; tick <= FLIGHT_TICKS; tick++) {
            this.run(String.format(Locale.ROOT, "tp @a %.3f %.3f %.3f %.2f %.2f",
                    x, y + 0.5 * tick, z + tick, yaw + 1.5 * tick, pitch));
            this.context.waitTick();
        }
        this.run("gamerule advance_time false");
        this.screenshot(name);
        this.context.waitTicks(40);
        this.screenshot(name + "_settled");
    }
}
