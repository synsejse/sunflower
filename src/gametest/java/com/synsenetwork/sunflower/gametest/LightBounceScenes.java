package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** Places that daylight only gets into by way of other surfaces, or that none may get into, and sides in the shade. */
final class LightBounceScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");

    /** How much brighter the end of the passage should be if light may go on over all surfaces. */
    private static final double MIN_BOUNCE_GAIN = 1.2;
    /** Dithering can lift black by one step of 255. */
    private static final int MAX_SEALED_LIGHT = 1;
    /** How much brighter the floor should be beside the sunlit strip than a short way away. */
    private static final double MIN_STRIP_RATIO = 1.4;
    /** How much brighter the north side of a cube should be than its west side under clouds. */
    private static final double MIN_SIDE_RATIO = 1.05;

    LightBounceScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /**
     * A passage around two corners, and next to it a sealed room. All walls are one block thick. In the end a window
     * and a lamp in there must leave no light behind.
     */
    void passage() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("276.5 -58.5 10.5 180 10");
        this.run("time set " + NOON);
        this.run("fill 270 -61 0 282 -55 12 white_concrete");
        this.run("fill 271 -60 1 273 -56 11 air");
        this.run("fill 274 -60 9 277 -56 11 air");
        this.run("fill 275 -60 1 277 -56 8 air");
        this.run("fill 271 -60 0 273 -56 0 air");
        // A long view along the ceiling catches light that leaks through it at grazing angles.
        this.run("fill 278 -61 12 282 -55 96 white_concrete hollow");
        this.run("fill 279 -60 1 281 -56 12 air");
        this.run("fill 274 -60 5 274 -56 7 red_concrete");
        this.run("setblock 276 -60 3 polished_andesite");
        // The daylight drifts with the clouds, and the eyes would make up for the bounces.
        this.configure(config -> {
            config.clouds = false;
            config.eyeAdaptationStrength = 0;
        });

        this.configure(config -> config.lightBounces = 1);
        double once = this.light("bounces_around_corner_1");
        this.configure(config -> config.lightBounces = SunflowerConfig.MAX_LIGHT_BOUNCES);
        double often = this.light("bounces_around_corner_" + SunflowerConfig.MAX_LIGHT_BOUNCES);
        this.configure(config -> config.lightBounces = new SunflowerConfig().lightBounces);
        this.light("bounces_around_corner");
        if (often < MIN_BOUNCE_GAIN * once) {
            throw new AssertionError(String.format(Locale.ROOT,
                    "Light from all bounces is %.1f/255 around the corner, that of one %.1f", often, once));
        }

        this.goTo(NOON, "272.5 -58 -6.5 0 5");
        this.screenshot("bounces_entrance");
        this.goTo(NOON, "280.5 -58.5 10.5 0 0");
        this.checkSealed("bounces_sealed_room");

        this.goTo(NOON, "280.5 -58.5 10.5 180 10");
        this.run("fill 279 -55 2 281 -55 4 red_stained_glass");
        this.run("fill 279 -55 6 281 -55 8 blue_stained_glass");
        this.screenshot("bounces_stained_glass");
        this.run("fill 279 -55 1 281 -55 11 white_concrete");
        this.checkSealed("bounces_roof_closed");
        this.run("setblock 280 -59 4 glowstone");
        this.screenshot("bounces_lamp");
        this.run("setblock 280 -59 4 air");
        this.checkSealed("bounces_lamp_taken_away");

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.clouds = defaults.clouds;
            config.eyeAdaptationStrength = defaults.eyeAdaptationStrength;
        });
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private void checkSealed(String name) {
        // Check the finished picture too. Fog can light up a room even when the rays found nothing.
        this.checkBlack(name, this.picture(name));
        this.checkBlack(name + "_diffuse", this.indirectPicture(name));
    }

    private void checkBlack(String name, BufferedImage picture) {
        for (int y = 0; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                int color = picture.getRGB(x, y);
                int light = Math.max(ARGB.red(color), Math.max(ARGB.green(color), ARGB.blue(color)));
                if (light > MAX_SEALED_LIGHT) {
                    throw new AssertionError(name + " has light of " + light + "/255 at " + x + ", " + y);
                }
            }
        }
    }

    /** The mean of the indirect light in the picture. */
    private double light(String name) {
        return this.mean(this.diffuseLight(name));
    }

    private double mean(BufferedImage picture) {
        long sum = 0;
        for (int y = 0; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                sum += ARGB.green(picture.getRGB(x, y));
            }
        }
        return (double) sum / (picture.getWidth() * picture.getHeight());
    }

    /** Takes a picture and one of its indirect light, and gives that. */
    private BufferedImage diffuseLight(String name) {
        this.screenshot(name);
        return this.indirectPicture(name);
    }

    private BufferedImage indirectPicture(String name) {
        this.configure(config -> config.debugView = DebugView.DIFFUSE_GI);
        BufferedImage picture = this.picture(name + "_diffuse");
        this.configure(config -> config.debugView = DebugView.NONE);
        return picture;
    }

    /**
     * An overhang lets the noon sun reach just the bottom eighth of a wall. Light from the narrow strip should be
     * strongest where the floor meets the wall.
     */
    void sunlitCorner() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("1200.5 -59 23.5 180 32");
        this.run("time set " + NOON);
        this.run("fill 1190 -60 18 1210 -60 35 gray_concrete");
        this.run("fill 1190 -59 20 1210 -55 20 smooth_quartz");
        this.run("fill 1190 -57 21 1210 -57 22 smooth_quartz_slab[type=top]");
        this.configure(config -> {
            config.ambientIntensity = 0.25F;
            config.clouds = false;
            config.sunDiameter = 0;
        });
        BufferedImage diffuse = this.diffuseLight("bounces_strip");

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.ambientIntensity = defaults.ambientIntensity;
            config.clouds = defaults.clouds;
            config.sunDiameter = defaults.sunDiameter;
        });
        this.toggleHud();
        this.run("gamemode creative @a");

        int width = diffuse.getWidth();
        int height = diffuse.getHeight();
        int near = height * 51 / 100 + 2;
        int offset = height / 24;
        int rows = height / 120;
        long besideWall = 0;
        long fartherAway = 0;
        for (int y = near; y < near + rows; y++) {
            for (int x = width / 4; x < width * 3 / 4; x++) {
                besideWall += ARGB.green(diffuse.getRGB(x, y));
                fartherAway += ARGB.green(diffuse.getRGB(x, y + offset));
            }
        }
        if (besideWall <= MIN_STRIP_RATIO * fartherAway) {
            throw new AssertionError(String.format(Locale.ROOT,
                    "Light beside the sunlit strip is only %.2f times as bright as farther away",
                    (double) besideWall / fartherAway));
        }
    }

    /** A corner in the shade, whose two sides must not look like one. */
    void shadedSides() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("1226.5 -58.5 16.5 -45 0");
        this.run("fill 1230 -60 20 1235 -53 25 white_concrete");
        this.run("time set " + NOON);
        this.setWeather(Weather.RAIN);
        BufferedImage diffuse = this.diffuseLight("bounces_shaded_sides");
        this.setWeather(Weather.CLEAR);
        this.toggleHud();
        this.run("gamemode creative @a");

        int width = diffuse.getWidth();
        int height = diffuse.getHeight();
        long north = 0;
        long west = 0;
        for (int y = height * 2 / 5; y < height * 3 / 5; y++) {
            for (int x = width / 50; x < width / 10; x++) {
                north += ARGB.green(diffuse.getRGB(width / 2 - x, y));
                west += ARGB.green(diffuse.getRGB(width / 2 + x, y));
            }
        }
        LOGGER.info("The north side in the shade is {} times as bright as the west side", (double) north / west);
        if (north <= MIN_SIDE_RATIO * west) {
            throw new AssertionError(String.format(Locale.ROOT,
                    "The north side in the shade is only %.2f times as bright as the west side",
                    (double) north / west));
        }
    }
}
