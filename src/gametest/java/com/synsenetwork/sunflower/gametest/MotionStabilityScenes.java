package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/**
 * Motion across a mirror, flames smaller than a pixel, the first frames after a lamp goes out, and what comes to light
 * behind something that moves.
 */
final class MotionStabilityScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final String POOL = "1100.5 -51 39.5 180 13";
    private static final int STRAFE_TICKS = 6;
    private static final int PILLAR_FRAMES = 40;
    private static final double PILLAR_BLOCKS_PER_FRAME = 0.1;
    private static final int BLOCK_PIXELS = 4;
    /** Of 255. It would be 0.35 with a trail behind the pillar, and 0.16 is noise. */
    private static final double MAX_TRAIL = 0.25;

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

    /** The wall behind a pillar that has moved on has to look the same as when the pillar has long been there. */
    void movingPillar() {
        this.buildDetailedWall();
        this.run("summon block_display 1695 -61 %s {block_state:{id:\"minecraft:granite\"},transformation:{"
                .formatted(WALL_Z) + "left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
                + "translation:[0f,0f,0f],scale:[1f,8f,1f]}}");
        this.run("gamemode spectator @a");
        this.toggleHud();
        // Light takes a few frames to follow, which is not what this is about.
        this.configure(config -> {
            config.sunShadows = false;
            config.diffuseGi = false;
            config.eyeAdaptationStrength = 0;
        });
        this.goTo(MORNING, WALL_VIEW.formatted(WALL_Z));
        this.settle();

        for (int i = 0; i < PILLAR_FRAMES; i++) {
            this.context.runOnClient(client -> {
                for (Entity entity : client.level.entitiesForRendering()) {
                    if (entity instanceof Display) {
                        entity.setPos(entity.position().add(0, 0, PILLAR_BLOCKS_PER_FRAME));
                        entity.setOldPosAndRot();
                    }
                }
                client.renderFrame(true);
            });
        }
        BufferedImage moving = this.picture(this.screenshotNow("pillar_moving"));
        BufferedImage standing = this.picture("pillar_standing");

        Difference difference = this.difference(moving, standing, BLOCK_PIXELS);
        LOGGER.info("The wall that a pillar has come from is {} of 255 off", difference.absolute());
        if (difference.absolute() > MAX_TRAIL) {
            throw new AssertionError("A moving pillar leaves a trail: " + difference);
        }

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.sunShadows = defaults.sunShadows;
            config.diffuseGi = defaults.diffuseGi;
            config.eyeAdaptationStrength = defaults.eyeAdaptationStrength;
        });
        this.run("kill @e[type=block_display]");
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
