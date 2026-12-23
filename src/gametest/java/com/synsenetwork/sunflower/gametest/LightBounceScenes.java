package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** Places that daylight only gets into by way of other surfaces, or that none may get into. */
final class LightBounceScenes extends SceneGroup {
    private static final int SETTLE_TICKS = 40;
    /** How much brighter the end of the passage should be if light may go on over all surfaces. */
    private static final double MIN_BOUNCE_GAIN = 1.2;
    /**
     * Of 255. How much brighter some of a white room without any light may be than the rest. The light that caves have
     * by themselves is even.
     */
    private static final int MAX_SEALED_DIFFERENCE = 2;
    /** How much brighter the floor should be beside the sunlit strip than a short way away. */
    private static final double MIN_STRIP_RATIO = 1.4;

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
        this.goTo(NOON, "276.5 -58.5 10.5 180 10", SETTLE_TICKS);
        this.run("fill 270 -61 0 282 -55 12 white_concrete");
        this.run("fill 271 -60 1 273 -56 11 air");
        this.run("fill 274 -60 9 277 -56 11 air");
        this.run("fill 275 -60 1 277 -56 8 air");
        this.run("fill 271 -60 0 273 -56 0 air");
        this.run("fill 279 -60 1 281 -56 11 air");
        this.run("fill 274 -60 5 274 -56 7 red_concrete");
        this.run("setblock 276 -60 3 polished_andesite");
        // The daylight drifts with the clouds, and the eyes would make up for the bounces.
        this.configure(config -> {
            config.clouds = false;
            config.eyeAdaptation = false;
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

        this.goTo(NOON, "272.5 -58 -6.5 0 5", SETTLE_TICKS);
        this.screenshot("bounces_entrance");
        this.goTo(NOON, "280.5 -58.5 10.5 180 10", 0);
        this.checkSealed("bounces_sealed_room");

        this.run("fill 279 -55 2 281 -55 4 red_stained_glass");
        this.run("fill 279 -55 6 281 -55 8 blue_stained_glass");
        this.context.waitTicks(SETTLE_TICKS);
        this.screenshot("bounces_stained_glass");
        this.run("fill 279 -55 1 281 -55 11 white_concrete");
        this.checkSealed("bounces_roof_closed");
        this.run("setblock 280 -59 4 glowstone");
        this.context.waitTicks(SETTLE_TICKS);
        this.screenshot("bounces_lamp");
        this.run("setblock 280 -59 4 air");
        this.checkSealed("bounces_lamp_taken_away");

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.clouds = defaults.clouds;
            config.eyeAdaptation = defaults.eyeAdaptation;
        });
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private void checkSealed(String name) {
        BufferedImage picture = this.diffuseLight(name);
        int darkest = 255;
        int brightest = 0;
        for (int y = 0; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                int light = ARGB.green(picture.getRGB(x, y));
                darkest = Math.min(darkest, light);
                brightest = Math.max(brightest, light);
            }
        }
        if (brightest - darkest > MAX_SEALED_DIFFERENCE) {
            throw new AssertionError(String.format(Locale.ROOT,
                    "Light from %d to %d of 255 in %s, where none can get in", darkest, brightest, name));
        }
    }

    /** The mean of the indirect light in the picture. */
    private double light(String name) {
        BufferedImage picture = this.diffuseLight(name);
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
        this.context.waitTicks(SETTLE_TICKS);
        this.screenshot(name);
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
        this.goTo(NOON, "300.5 -59 23.5 180 32", SETTLE_TICKS);
        this.run("fill 290 -60 18 310 -60 35 gray_concrete");
        this.run("fill 290 -59 20 310 -55 20 smooth_quartz");
        this.run("fill 290 -57 21 310 -57 22 smooth_quartz_slab[type=top]");
        this.configure(config -> {
            config.ambientIntensity = 0.25F;
            config.clouds = false;
            config.softSunShadows = false;
        });
        BufferedImage diffuse = this.diffuseLight("bounces_strip");

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.ambientIntensity = defaults.ambientIntensity;
            config.clouds = defaults.clouds;
            config.softSunShadows = defaults.softSunShadows;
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
}
