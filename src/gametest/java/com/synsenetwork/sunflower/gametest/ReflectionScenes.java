package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** Light in reflections of a pool, a polished floor and of metal. */
final class ReflectionScenes extends SceneGroup {
    /** Minimum increase in the reflected wall's blue channel, in steps of the screenshot. */
    private static final int MIN_BLUE_GAIN = 4;
    private static final float POLISHED_ROUGHNESS = 0.05F;
    /**
     * How much brighter lamps in a mirror's mirror must be than the wall beside them. They are 1.4 times as bright, and
     * 1.1 times if gold in a reflection counts as matte.
     */
    private static final double MIN_MIRROR_CONTRAST = 1.25;
    /** Vanilla's default, in degrees from the bottom to the top of the picture. */
    private static final double FIELD_OF_VIEW = 70;
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");

    ReflectionScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** A window over a polished floor and a still pool. The wall behind it lies near the edge of the loaded world. */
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

    /**
     * A dark hall between two walls of gold. Lamps in the wall ahead, just out of the picture to the left and right,
     * can only show in it where it mirrors the wall behind and that mirrors the lamps.
     */
    void facingMirrors() {
        this.run("fill -13 200 40 12 208 51 black_concrete");
        this.run("fill -12 201 41 11 207 50 air");
        this.run("fill -12 201 40 11 207 40 gold_block");
        this.run("fill -12 201 51 11 207 51 gold_block");
        this.run("fill -10 202 40 -8 205 40 sea_lantern");
        this.run("fill 7 202 40 9 205 40 sea_lantern");
        this.configure(config -> config.eyeAdaptation = false);
        this.goTo(NIGHT, "0.0 202.5 46.0 180 0", 100);
        BufferedImage picture = this.picture("reflection_facing_mirrors");
        this.configure(config -> config.eyeAdaptation = new SunflowerConfig().eyeAdaptation);

        // The lamps are 8.5 blocks to the side, and light from them has come 25 blocks.
        double tangent = 8.5 / 25;
        int offset = (int) (tangent / Math.tan(Math.toRadians(FIELD_OF_VIEW / 2)) * picture.getHeight() / 2);
        double lamps = this.greenOnBothSides(picture, offset);
        double wall = this.greenOnBothSides(picture, offset * 2);
        LOGGER.info("Lamps in the second mirror {}, the wall beside them {}", lamps, wall);
        if (lamps < MIN_MIRROR_CONTRAST * wall) {
            throw new AssertionError("Metal in a reflection shows no reflection of its own");
        }
    }

    /** Mean green around two places that are this many pixels to the left and right of the middle. */
    private double greenOnBothSides(BufferedImage picture, int offset) {
        int middle = picture.getWidth() / 2;
        int height = picture.getHeight();
        int radius = height / 72;
        long sum = 0;
        int samples = 0;
        for (int y = height * 2 / 5; y < height * 3 / 5; y++) {
            for (int x = offset - radius; x < offset + radius; x++) {
                sum += ARGB.green(picture.getRGB(middle - x, y)) + ARGB.green(picture.getRGB(middle + x, y));
                samples += 2;
            }
        }
        return (double) sum / samples;
    }
}
