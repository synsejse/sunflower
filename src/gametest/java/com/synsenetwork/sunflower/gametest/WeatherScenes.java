package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** Rain and snow in front of a dark wall, beside a roof, behind glass and in the light of lanterns. */
final class WeatherScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Of what a single frame shows of the streaks. */
    private static final double MIN_KEPT = 0.6;

    WeatherScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void courtyard() {
        String view = "1923.5 -58.4 0.5 -90 -4";
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("1923.5 -50 0.5");
        this.run("fill 1920 -61 -16 1938 -61 16 polished_deepslate");
        this.run("fill 1938 -60 -16 1938 -48 16 deepslate_bricks");
        this.run("fill 1925 -55 6 1937 -55 16 spruce_planks");
        this.run("fill 1929 -60 -12 1929 -56 -7 glass");
        for (int z : new int[]{-4, 4}) {
            this.run("fill 1931 -60 " + z + " 1931 -58 " + z + " dark_oak_fence");
            this.run("setblock 1931 -57 " + z + " lantern");
        }

        this.setWeather(Weather.RAIN);
        this.goTo(NOON, view);
        BufferedImage rain = this.picture("weather_rain");
        this.configure(config -> config.weatherEffects = false);
        BufferedImage dry = this.picture("weather_rain_off");
        this.configure(config -> config.taa = false);
        BufferedImage dryFrame = this.picture("weather_rain_off_no_taa");
        this.configure(config -> config.weatherEffects = true);
        BufferedImage rainFrame = this.picture("weather_rain_no_taa");
        this.configure(config -> config.taa = true);
        this.checkStreaks(this.streaks(rain, dry), this.streaks(rainFrame, dryFrame));

        this.goTo(NIGHT, view);
        this.screenshot("weather_rain_night");
        this.goTo(NOON, "1923.5 -58.4 0.5 -90 -60");
        this.screenshot("weather_rain_above");

        this.run("fillbiome 1912 -62 -16 1944 -42 16 snowy_plains");
        this.goTo(NOON, view);
        this.screenshot("weather_snow");
        this.goTo(NIGHT, view);
        this.screenshot("weather_snow_night");

        this.setWeather(Weather.CLEAR);
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** By how much of 255 the pixels in front of the wall differ, which has no puddles and splashes. */
    private double streaks(BufferedImage weather, BufferedImage dry) {
        int left = dry.getWidth() * 35 / 100;
        int top = dry.getHeight() * 10 / 100;
        int width = dry.getWidth() * 25 / 100;
        int height = dry.getHeight() * 25 / 100;
        return this.difference(weather.getSubimage(left, top, width, height),
                dry.getSubimage(left, top, width, height), 1).absolute();
    }

    /** Anti-aliasing averages over time, and no streak stays where it is. */
    private void checkStreaks(double kept, double single) {
        LOGGER.info("Rain changes the wall by {} of 255, and by {} without anti-aliasing", kept, single);
        if (kept < MIN_KEPT * single) {
            throw new AssertionError("Anti-aliasing wears away the rain: " + kept + " of " + single);
        }
    }
}
