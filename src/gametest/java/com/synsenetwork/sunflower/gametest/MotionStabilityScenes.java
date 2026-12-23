package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/** Motion across a mirror, flames smaller than a pixel and the first frames after a lamp goes out. */
final class MotionStabilityScenes extends SceneGroup {
    private static final String POOL = "1100.5 -51 39.5 180 13";
    private static final int STRAFE_TICKS = 6;

    MotionStabilityScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void reflections() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit(POOL);
        this.run("time set 11000");
        this.run("fill 1079 -60 10 1122 -53 45 stone_bricks");
        this.run("fill 1080 -59 11 1121 -53 44 water");
        for (int x = 1081; x <= 1120; x += 3) {
            this.run("fill " + x + " -52 16 " + x + " -44 16 quartz_pillar");
            this.run("setblock " + x + " -48 17 sea_lantern");
        }
        this.screenshot("pool_waves");

        // A flat mirror removes the motion of the waves. The reflected pillars are farther away than the water.
        this.configure(config -> config.waterWaves = false);
        this.screenshot("pool_mirror");
        this.configure(config -> config.debugView = DebugView.MOTION_VECTORS);
        this.settle();
        BufferedImage motion = this.strafe("pool_motion");
        this.configure(config -> {
            config.waterWaves = true;
            config.debugView = DebugView.NONE;
        });

        // On this horizontal line the water alone would have uniform red. Many pixels must fall on each side
        // of a gap in speed so that noise or a single stray particle cannot pass the check.
        int y = motion.getHeight() * 3 / 5;
        int[] speeds = new int[motion.getWidth() / 3];
        for (int i = 0; i < speeds.length; i++) {
            speeds[i] = ARGB.red(motion.getRGB(speeds.length + i, y));
        }
        Arrays.sort(speeds);
        int reflection = speeds[speeds.length / 5];
        int water = speeds[speeds.length * 4 / 5];
        if (water == 0 || reflection * 2 >= water) {
            throw new AssertionError("Expected slower reflected pillars, got " + reflection + " and " + water);
        }
    }

    void lamps() {
        // With the camera moving laterally the points of light pass through different parts of a pixel.
        this.run("fill 1073 -41 -31 1127 -29 -31 black_concrete");
        this.run("fill 1073 -38 -27 1127 -38 -27 deepslate");
        this.run("fill 1073 -34 -27 1127 -34 -27 deepslate");
        for (int x = 1075; x <= 1125; x += 5) {
            this.run("setblock " + x + " -37 -27 torch");
            this.run("setblock " + x + " -33 -27 lantern");
        }
        this.goTo(NIGHT, "1100.5 -36.5 39.5 180 0");
        this.settle();
        this.strafe("small_lamps");

        // A single lamp against a plain wall makes its afterimage easy to see. Keep the camera still.
        this.run("fill 1093 -41 23 1107 -34 42 stone_bricks hollow");
        this.run("fill 1094 -40 24 1106 -35 24 white_concrete");
        this.run("setblock 1100 -38 27 glowstone");
        this.goTo(NIGHT, "1100.5 -39 34.5 180 0");
        this.screenshot("single_lamp");
        this.run("setblock 1100 -38 27 air");
        for (int tick = 1; tick <= 4; tick++) {
            this.context.waitTick();
            this.screenshotNow("single_lamp_off_" + tick);
        }
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** At zero delta ticks the camera moves back from the end of the last tick to its beginning. */
    private BufferedImage strafe(String name) {
        this.context.getInput().holdKey(options -> options.keyLeft);
        try {
            this.context.waitTicks(STRAFE_TICKS);
            return this.picture(this.context.takeScreenshot(TestScreenshotOptions.of(name)
                    .withDestinationDir(SCREENSHOTS).withDeltaTicks(0)));
        } finally {
            this.context.getInput().releaseKey(options -> options.keyLeft);
        }
    }
}
