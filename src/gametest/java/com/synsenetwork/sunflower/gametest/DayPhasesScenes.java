package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** The five phases over the same forest, the color of the sky on both sides of night, and how dark nights are. */
final class DayPhasesScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Mirror dusk about midnight so the sun is just as far below the eastern horizon. */
    private static final int DAWN = 2 * NIGHT - DUSK;
    private static final int LOW_SUN = GOLDEN_HOUR - 250;
    /** A full cloud history takes 64 frames after each jump of the clock. */
    private static final int SETTLE_TICKS = 70;
    private static final String WEST = "14.823 128 58.499 105 3";
    private static final String EAST = "14.823 128 58.499 -105 3";
    /** Of its green, what a night keeps at most without the setting for bright ones. */
    private static final double MAX_DARK_NIGHT = 0.6;
    private static final int GREEN_SHIFT = 8;
    private static final int WALL_PIXELS = 80;

    DayPhasesScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void dayPhases() {
        this.run("gamemode spectator @a");
        this.toggleHud();

        // Hold the view still to compare cloud color, distant haze and light on the trees through sunset.
        this.goTo(NOON, WEST);
        this.screenshot("day_phases_daylight");
        this.goTo(LOW_SUN, WEST);
        this.screenshot("day_phases_golden_hour");
        this.goTo(SUNSET, WEST);
        this.screenshot("day_phases_sunset");
        this.goTo(DUSK, WEST);
        this.screenshot("day_phases_blue_hour");
        this.darkNights();
        this.unlitHouse();

        // Clouds and automatic exposure can change the sample even when the palette is the same.
        this.configure(config -> {
            config.clouds = false;
            config.eyeAdaptationStrength = 0;
            config.nightBrightness = 1;
        });
        // Blue hour has a stronger blue cast than moonlight at both ends of the night.
        int night = this.skyBlue(NIGHT, WEST, "midnight");
        int dusk = this.skyBlue(DUSK, WEST, "dusk");
        int dawn = this.skyBlue(DAWN, EAST, "dawn");
        if (night <= 0 || dusk <= night || dawn <= night) {
            throw new AssertionError("Sky blue minus red at dusk " + dusk + ", midnight " + night + ", dawn " + dawn);
        }

        this.goTo(SUNRISE, EAST);
        this.screenshot("day_phases_sunrise");
        this.configure(config -> {
            config.clouds = true;
            config.eyeAdaptationStrength = new SunflowerConfig().eyeAdaptationStrength;
            config.nightBrightness = new SunflowerConfig().nightBrightness;
        });
        this.toggleHud();
    }

    /** Eyes must not get used to nights that are set to be dark. */
    private void darkNights() {
        this.goTo(NIGHT, WEST);
        double dark = this.brightnessBelow(this.picture("day_phases_night"));
        this.configure(config -> config.nightBrightness = 1);
        double bright = this.brightnessBelow(this.picture("day_phases_bright_night"));
        this.configure(config -> config.nightBrightness = new SunflowerConfig().nightBrightness);
        LOGGER.info("The land is {} of 255 bright in a dark night and {} in a bright one", dark, bright);
        if (dark > bright * MAX_DARK_NIGHT) {
            throw new AssertionError("A dark night shows " + dark + " of a bright one's " + bright);
        }
    }

    /** Moonlight through the doorway must leave the room darker than the wall outside. */
    private void unlitHouse() {
        this.visit("13.5 200 64.5 -90 5");
        this.run("fill 20 200 60 28 205 68 oak_planks hollow");
        this.run("fill 20 201 62 20 203 66 air");
        BufferedImage picture = this.picture("day_phases_unlit_house");
        this.run("fill 20 200 60 28 205 68 air");

        int top = (picture.getHeight() - WALL_PIXELS) / 2;
        int middle = (picture.getWidth() - WALL_PIXELS) / 2;
        double room = this.blockMean(picture, middle, top, GREEN_SHIFT, WALL_PIXELS);
        double wall = this.blockMean(picture, middle - 3 * WALL_PIXELS, top, GREEN_SHIFT, WALL_PIXELS);
        if (room > wall) {
            throw new AssertionError("A house without lamps is " + room + " bright inside and " + wall + " outside");
        }
    }

    /** Mean excess of blue over red in the band of open sky above the horizon. */
    private int skyBlue(int time, String pose, String name) {
        this.goTo(time, pose);
        BufferedImage picture = this.picture("day_phases_" + name);
        int top = picture.getHeight() / 8;
        int bottom = picture.getHeight() / 4;
        int difference = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                int color = picture.getRGB(x, y);
                difference += ARGB.blue(color) - ARGB.red(color);
            }
        }
        return difference / ((bottom - top) * picture.getWidth());
    }
}
