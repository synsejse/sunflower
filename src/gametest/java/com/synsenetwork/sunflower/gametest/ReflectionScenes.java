package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** A window over a polished floor and a still pool. The wall behind it lies near the edge of the loaded world. */
final class ReflectionScenes extends SceneGroup {
    /** Minimum increase in the reflected wall's blue channel, in steps of the screenshot. */
    private static final int MIN_BLUE_GAIN = 4;
    private static final float POLISHED_ROUGHNESS = 0.05F;

    ReflectionScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void acrossPool() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(MORNING, "0.5 142.5 56.5 0 11", 230);
        this.run("fill -50 138 55 50 140 92 black_concrete");
        this.run("fill 1 139 56 49 140 91 water");
        this.run("fill -88 141 213 88 250 213 black_concrete");
        this.configure(config -> {
            config.integratedPbr = false;
            config.defaultRoughness = POLISHED_ROUGHNESS;
            config.waterWaves = false;
            config.eyeAdaptation = false;
            config.clouds = false;
            config.fog = false;
        });
        this.context.waitTicks(60);
        // Haze should lighten the reflection of the dark wall even though the mirror is close to the camera.
        BufferedImage wall = this.picture("reflection_wall");
        this.configure(config -> config.fog = true);
        this.context.waitTicks(40);
        BufferedImage haze = this.picture("reflection_haze");

        // Only the glass between the mirror and the wall changes color.
        this.run("fill -42 142 88 42 158 88 red_stained_glass");
        this.context.waitTicks(60);
        BufferedImage red = this.picture("reflection_red");
        this.run("fill -42 142 88 42 158 88 blue_stained_glass");
        this.context.waitTicks(60);
        BufferedImage blue = this.picture("reflection_blue");
        this.toggleHud();
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.integratedPbr = defaults.integratedPbr;
            config.defaultRoughness = defaults.defaultRoughness;
            config.waterWaves = defaults.waterWaves;
            config.eyeAdaptation = defaults.eyeAdaptation;
            config.clouds = defaults.clouds;
            config.fog = defaults.fog;
        });

        this.checkReflectedWall(wall, haze, "Haze");
        this.checkReflectedWall(red, blue, "Stained glass");
    }

    private void checkReflectedWall(BufferedImage before, BufferedImage after, String effect) {
        // The middle of the reflected wall lies over water on the left and polished concrete on the right.
        int width = before.getWidth();
        int height = before.getHeight();
        for (int center : new int[]{width * 2 / 5, width * 3 / 5}) {
            long gain = 0;
            int samples = 0;
            for (int y = height * 9 / 16; y < height * 7 / 10; y++) {
                for (int x = center - width / 32; x < center + width / 32; x++) {
                    gain += ARGB.blue(after.getRGB(x, y)) - ARGB.blue(before.getRGB(x, y));
                    samples++;
                }
            }
            if (gain < MIN_BLUE_GAIN * samples) {
                String surface = center < width / 2 ? "water" : "polished concrete";
                throw new AssertionError(effect + " missing from the reflection in " + surface);
            }
        }
    }
}
