package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** The five phases over the same forest and the color of the sky on both sides of night. */
final class DayPhasesScenes extends SceneGroup {
    /** Mirror dusk about midnight so the sun is just as far below the eastern horizon. */
    private static final int DAWN = 2 * NIGHT - DUSK;
    private static final int LOW_SUN = GOLDEN_HOUR - 250;
    /** A full cloud history takes 64 frames after each jump of the clock. */
    private static final int SETTLE_TICKS = 70;
    private static final String WEST = "14.823 128 58.499 105 3";
    private static final String EAST = "14.823 128 58.499 -105 3";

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
        this.goTo(NIGHT, WEST);
        this.screenshot("day_phases_night");

        // Clouds and automatic exposure can change the sample even when the palette is the same.
        this.configure(config -> {
            config.clouds = false;
            config.eyeAdaptationStrength = 0;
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
        });
        this.toggleHud();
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
