package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** The sky and what falls from it. */
final class SkyScenes extends SceneGroup {
    /** Half brightness in the green channel of the 8-bit picture, and a jump large enough to look like a blink. */
    private static final int BRIGHT_STAR = 128;
    private static final int STAR_FLASH = 96;
    private static final double MAX_FLASH_SHARE = 0.05;

    SkyScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** The sky through a day, the moon's phases and bad weather, above the landscape and in its light. */
    void overworldSkies() {
        String overForest = "14.823 87 58.499 -72.3 10";
        this.toggleHud();
        this.goTo(SUNRISE, "14.823 110 58.499 -90 0", 100);
        this.screenshot("sky_sunrise");
        this.goTo(NOON, "14.823 100 58.499 0 -35", 40);
        this.screenshot("sky_noon_sun");
        this.goTo(NOON, overForest, 40);
        this.screenshot("sky_noon_forest");
        this.goTo(GOLDEN_HOUR, overForest, 20);
        this.screenshot("sky_golden_hour_forest");
        this.goTo(GOLDEN_HOUR, "14.823 135 58.499 90 0", 40);
        this.screenshot("sky_golden_hour_sun");
        this.goTo(SUNSET, "14.823 135 58.499 90 0", 10);
        this.screenshot("sky_sunset");
        this.goTo(DUSK, "14.823 135 58.499 90 0", 10);
        this.screenshot("sky_dusk");
        this.goTo(NIGHT, overForest, 20);
        this.screenshot("sky_midnight_forest");
        this.goTo(NIGHT, "14.823 100 58.499 0 -32", 20);
        this.screenshot("sky_midnight_moon");

        int fov = this.context.computeOnClient(client -> client.options.fov().get());
        this.context.runOnClient(client -> client.options.fov().set(30));
        for (int phase = 0; phase < 8; phase++) {
            this.goTo(NIGHT + phase * DAY_TICKS, "14.823 100 58.499 0 -50", 10);
            this.screenshot("sky_moon_phase_" + phase);
        }
        this.context.runOnClient(client -> client.options.fov().set(fov));

        // Weather takes 100 ticks to come and go.
        this.run("weather rain 1000000");
        this.goTo(NOON, overForest, 120);
        this.screenshot("sky_rain_forest");
        this.goTo(GOLDEN_HOUR, "14.823 135 58.499 90 0", 40);
        this.screenshot("sky_rain_sun");
        this.run("weather thunder 1000000");
        this.goTo(NOON, overForest, 120);
        this.screenshot("sky_thunder_forest");
        this.run("weather clear 1000000");
        this.toggleHud();
    }

    /** Turn by less than a tenth of a pixel at the center. A star should cross the pixel edge gradually. */
    void starMotion() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        // Keep only the sky and its stars. Temporal filtering would hide jumps between samples.
        this.configure(config -> {
            config.clouds = false;
            config.nightNebulae = false;
            config.eyeAdaptation = false;
            config.taa = false;
            config.fxaa = false;
        });
        this.goTo(NIGHT + DAY_TICKS, "202 220 190 151 -35", 60);
        BufferedImage before = this.picture("stars_before_turn");
        this.goTo(NIGHT + DAY_TICKS, "202 220 190 151.01 -35", 8);
        BufferedImage after = this.picture("stars_after_turn");
        this.configure(config -> {
            config.clouds = true;
            config.nightNebulae = true;
            config.eyeAdaptation = true;
            config.taa = true;
            config.fxaa = true;
        });
        this.toggleHud();

        // Stay near the center, clear of the horizon and the moon.
        int bright = 0;
        int flashes = 0;
        for (int y = before.getHeight() / 4; y < 3 * before.getHeight() / 4; y++) {
            for (int x = before.getWidth() / 4; x < 3 * before.getWidth() / 4; x++) {
                int first = ARGB.green(before.getRGB(x, y));
                int second = ARGB.green(after.getRGB(x, y));
                if (Math.max(first, second) < BRIGHT_STAR) {
                    continue;
                }
                bright++;
                if (Math.abs(first - second) >= STAR_FLASH) {
                    flashes++;
                }
            }
        }

        if (bright == 0 || flashes > MAX_FLASH_SHARE * bright) {
            throw new AssertionError("Star motion: " + flashes + " flashes among " + bright + " bright pixels");
        }
    }

    /**
     * Stars, nebulae, aurora, snow, a sandstorm, rain and a rainbow, above a platform in the sky. It has a pool, a
     * roof, leaves and a window to look at them from, and its biome changes. The End's flash is in
     * {@link DimensionScenes}.
     */
    void nightSky() {
        this.run("gamemode spectator @a");
        this.toggleHud();

        String overPool = "202 152 190 0 4";
        String toZenith = "202 152 190 180 -50";
        String inTheOpen = "202 152 192 0 0";
        String underRoof = "194 152 206 -90 0";
        this.goTo(NIGHT, overPool, 200);
        this.run("fill 184 149 184 220 150 220 grass_block");
        this.run("fill 198 150 196 208 150 204 water");
        this.run("fill 188 155 200 196 155 212 oak_planks");
        this.run("fill 210 155 200 218 155 212 oak_leaves[persistent=true]");
        this.run("fill 197 151 208 197 154 212 red_stained_glass");
        this.run("setblock 206 151 208 lantern");

        // Each night has its own nebulae. None of these has a full moon, which would bring an aurora to snowy biomes.
        this.run("fillbiome 184 148 184 220 164 220 plains");
        for (int day = 1; day <= 3; day++) {
            this.goTo(NIGHT + day * DAY_TICKS, toZenith, 60);
            this.screenshot("night_sky_nebulae_" + day);
        }
        this.configure(config -> config.nightNebulae = false);
        this.screenshot("night_sky_no_nebulae");
        this.configure(config -> config.stars = false);
        this.screenshot("night_sky_nothing");
        this.configure(config -> {
            config.stars = true;
            config.nightNebulae = true;
        });
        this.goTo(NIGHT + DAY_TICKS, overPool, 40);
        this.screenshot("night_sky_pool");
        float roughness = SunflowerConfig.HANDLER.instance().defaultRoughness;
        this.configure(config -> config.defaultRoughness = 0.15F);
        this.screenshot("night_sky_glossy");
        this.configure(config -> config.defaultRoughness = roughness);

        this.run("fillbiome 184 148 184 220 164 220 snowy_plains");
        this.goTo(NIGHT, "202 152 190 180 -35", 100);
        this.screenshot("night_sky_aurora");
        this.goTo(NIGHT, overPool, 20);
        this.screenshot("night_sky_aurora_pool");
        this.configure(config -> config.aurora = false);
        this.screenshot("night_sky_no_aurora");
        this.configure(config -> config.aurora = true);

        // Weather takes 100 ticks to come and go.
        this.run("weather rain 1000000");
        this.goTo(NOON, inTheOpen, 140);
        this.screenshot("weather_snow");
        this.goTo(NIGHT, inTheOpen, 20);
        this.screenshot("weather_snow_night");
        this.run("fillbiome 184 148 184 220 164 220 desert");
        this.goTo(NOON, inTheOpen, 100);
        this.screenshot("weather_sandstorm");

        this.run("fillbiome 184 148 184 220 164 220 plains");
        this.goTo(NOON, inTheOpen, 100);
        this.screenshot("weather_rain");
        this.configure(config -> config.weatherEffects = false);
        this.context.runOnClient(client -> {
            WeatherRenderState weather = client.gameRenderer.gameRenderState().levelRenderState.weatherRenderState;
            if (weather.radius != 0 || !weather.rainColumns.isEmpty() || !weather.snowColumns.isEmpty()) {
                throw new AssertionError("Minecraft still extracts precipitation with weather effects off");
            }
        });
        this.screenshot("weather_rain_off");
        this.configure(config -> config.weatherEffects = true);
        this.goTo(NOON, "202 152 192 0 -60", 10);
        this.context.runOnClient(client -> {
            if (client.gameRenderer.gameRenderState().levelRenderState.weatherRenderState.rainColumns.isEmpty()) {
                throw new AssertionError("Missing rain columns after enabling weather effects");
            }
        });
        this.screenshot("weather_rain_upwards");
        this.goTo(NOON, underRoof, 20);
        this.screenshot("weather_rain_from_under_roof");
        this.goTo(NOON, "214 152 206 90 0", 20);
        this.screenshot("weather_rain_from_under_leaves");
        this.goTo(NOON, "192 152 210 -90 0", 20);
        this.screenshot("weather_rain_through_glass");
        this.goTo(NIGHT, inTheOpen, 20);
        this.screenshot("weather_rain_night");

        // The ground dries with a half-life of 600 ticks, so the rainbow outlasts the rain.
        this.context.waitTicks(900);
        this.run("weather clear 1000000");
        this.goTo(GOLDEN_HOUR - 1250, "202 152 206 -90 -10", 160);
        this.screenshot("night_sky_rainbow");
        this.configure(config -> config.rainbows = false);
        this.screenshot("night_sky_no_rainbow");
        this.configure(config -> config.rainbows = true);
        this.toggleHud();
    }
}
