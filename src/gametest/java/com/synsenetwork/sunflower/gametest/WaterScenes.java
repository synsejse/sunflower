package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.ARGB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** Water and glass. */
final class WaterScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Narrower than the lines of light on the floor of the pool. */
    private static final int BLOCK_PIXELS = 4;
    /** How much of 255 the lines and the dark between them are at least off an even light. */
    private static final double MIN_CAUSTICS = 3;
    /** How much of 255 they may change the average, which the display's gamma also does. */
    private static final double MAX_CAUSTICS_LIGHT = 6;
    /** How much of 255 the floor of a narrow pool is at least brighter where the low sun reaches it. */
    private static final double MIN_LOW_SUNLIGHT = 5;
    /** How much of 255 a cave below a river may be darker because light bends in water. */
    private static final double MAX_CAVE_SHADE = 3;
    private static final int RED_SHIFT = 16;
    private static final int WINDOW_PIXELS = 12;
    private static final double MIN_GLOW = 30;
    /** How much of 255 the frame of a pane is at least brighter than its middle before a black wall. */
    private static final int MIN_FRAME_CONTRAST = 40;

    WaterScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** A pool with walls of glass around, in front of and within it, seen from above, through glass and from below. */
    void waterAndGlass() {
        this.run("gamemode spectator @a");
        this.visit("400.5 -50 -4.5");
        this.run("fill 390 -60 2 411 -54 22 sandstone");
        this.run("fill 391 -59 3 410 -54 21 water");
        this.run("fill 391 -59 16 410 -56 21 sand");
        this.run("fill 391 -55 19 410 -55 21 sand");
        this.run("setblock 394 -59 6 sea_lantern");
        this.run("setblock 405 -59 12 oak_fence[waterlogged=true]");
        // Glass within the water, a window into it, and a wall of blocks that share their frames.
        this.run("fill 398 -59 10 402 -55 10 lime_stained_glass");
        this.run("fill 403 -58 2 408 -55 2 glass");
        this.run("fill 392 -53 5 396 -49 5 red_stained_glass");
        this.run("fill 397 -53 5 399 -49 5 blue_stained_glass");
        this.run("fill 400 -53 5 404 -49 5 glass");
        this.run("fill 406 -53 5 409 -50 5 glass_pane");
        // Layers of every kind behind each other, and a screen for the colored light behind them.
        this.run("fill 420 -60 0 432 -60 12 white_concrete");
        this.run("fill 421 -59 3 423 -57 3 red_stained_glass");
        this.run("fill 422 -59 5 424 -57 5 yellow_stained_glass");
        this.run("fill 423 -59 7 425 -57 7 light_blue_stained_glass");
        this.run("fill 427 -59 3 428 -57 3 tinted_glass");
        this.run("fill 429 -59 3 430 -57 3 ice");
        this.run("setblock 428 -59 6 slime_block");
        this.run("setblock 430 -59 6 honey_block");
        this.run("fill 426 -59 10 430 -57 10 magenta_stained_glass_pane");
        this.run("setblock 428 -59 11 lantern");
        // A waterfall.
        this.run("fill 414 -60 14 418 -52 18 stone");
        this.run("setblock 416 -51 14 water");

        this.goTo(NOON + 1500, "400.5 -50 -3.5 0 28");
        this.screenshot("water_through_glass");
        this.goTo(MORNING, "409.5 -51.5 8.5 60 25");
        this.screenshot("water_morning");
        this.goTo(NOON, "400.5 -51 14.5 0 50");
        this.screenshot("water_shore_foam");
        this.goTo(GOLDEN_HOUR, "409.5 -52 12.5 90 8");
        this.screenshot("water_golden_hour");
        // Rings around the drops, except below the roof.
        this.setWeather(Weather.RAIN);
        this.run("fill 400 -50 6 409 -50 11 stone");
        this.goTo(NOON, "398.5 -52 12 -90 45");
        this.screenshot("water_rain");
        this.run("fill 400 -50 6 409 -50 11 air");
        this.setWeather(Weather.CLEAR);
        this.goTo(NOON, "405.5 -59 -2.5 0 -5");
        this.screenshot("water_window");
        this.goTo(NOON, "400.5 -58.5 4.5 0 15");
        this.screenshot("underwater_caustics");
        this.goTo(NOON, "400.5 -58.5 13.5 180 -40");
        this.screenshot("underwater_surface");
        this.goTo(NOON, "416.5 -56 6.5 0 10");
        this.screenshot("waterfall");

        this.goTo(NOON + 1500, "423.5 -57 -2.5 0 15");
        this.screenshot("glass_layers");
        this.goTo(NOON + 1500, "429.5 -57 -2.5 0 15");
        this.screenshot("glass_kinds");
        this.goTo(NIGHT, "428.5 -57 5.5 0 15");
        this.screenshot("glass_lantern_night");

        this.goTo(NOON + 1500, "400.5 -50 -3.5 0 28");
        this.configure(config -> config.debugView = DebugView.SUN_SHADOW);
        this.screenshot("water_debug_sun_shadow");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.waterWaves = false;
            config.waterCaustics = false;
            config.waterFoam = false;
            config.fancyGlass = false;
        });
        this.screenshot("water_plain");
        this.configure(config -> {
            config.waterWaves = true;
            config.waterCaustics = true;
            config.waterFoam = true;
            config.fancyGlass = true;
        });
        this.settle();
        this.layerMotion();

        // Both the water surface and the connected panes come from the same blocks and the same vertex layer.
        this.run("fill 404 -54 11 407 -54 11 magenta_stained_glass_pane[waterlogged=true]");
        this.goTo(NOON, "405.5 -53 8.5 0 25");
        this.screenshot("waterlogged_panes");
        this.run("gamemode creative @a");
    }

    /** Two panes with one in between that is connected to neither. Each of them keeps its whole frame. */
    void brokenWindow() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("440.5 -58.5 0.5 0 0");
        this.run("fill 432 -60 6 448 -54 6 black_concrete");
        this.run("setblock 439 -57 3 glass_pane[east=true,west=true] strict");
        this.run("setblock 440 -57 3 glass_pane strict");
        this.run("setblock 441 -57 3 glass_pane[east=true,west=true] strict");
        this.goTo(NOON, "440.5 -58.12 0.5 0 0");
        BufferedImage picture = this.picture("glass_broken_window");
        this.toggleHud();
        this.run("gamemode creative @a");

        // Both the panes and the eyes are at half the height of the picture, and the wall is wider than it.
        int row = picture.getHeight() / 2;
        int middle = ARGB.green(picture.getRGB(picture.getWidth() * 38 / 100, row));
        int frames = 0;
        boolean inFrame = false;
        for (int x = 0; x < picture.getWidth(); x++) {
            boolean isBright = ARGB.green(picture.getRGB(x, row)) - middle > MIN_FRAME_CONTRAST;
            frames += isBright && !inFrame ? 1 : 0;
            inFrame = isBright;
        }
        if (frames != 4) {
            throw new AssertionError(frames + " frames across two panes that aren't connected");
        }
    }

    /** The frames of the glass and the water should move ahead of what shows through them as the camera strafes. */
    private void layerMotion() {
        this.configure(config -> config.debugView = DebugView.MOTION_VECTORS);
        this.context.getInput().holdKey(options -> options.keyLeft);
        this.context.waitTicks(5);
        this.context.takeScreenshot(TestScreenshotOptions.of("water_glass_motion")
                .withDestinationDir(SCREENSHOTS).withDeltaTicks(0));
        this.context.getInput().releaseKey(options -> options.keyLeft);

        // A still camera leaves only the particles moving. One goes through the G-buffer, the other through
        // translucency. At zero delta ticks they are part of a tick behind their last extracted positions.
        this.goTo(NOON, "400.5 -50 -3.5 0 0");
        this.settle();
        this.context.runOnClient(client -> {
            Particle flame = client.particleEngine.createParticle(ParticleTypes.FLAME, 401.5, -47.5, 0.5, 0, 0, 0);
            Particle smoke = client.particleEngine.createParticle(
                    ParticleTypes.CAMPFIRE_COSY_SMOKE, 401.5, -49.3, 0.5, 0, 0, 0);
            if (flame == null || smoke == null) {
                throw new AssertionError("Missing flame or smoke");
            }
            flame.setParticleSpeed(-0.15, 0, 0);
            smoke.setParticleSpeed(-0.15, 0, 0);
        });
        this.context.waitTicks(5);
        BufferedImage motion = this.picture(this.context.takeScreenshot(TestScreenshotOptions.of("particle_motion")
                .withDestinationDir(SCREENSHOTS).withDeltaTicks(0)));
        this.configure(config -> config.debugView = DebugView.NONE);

        // Red marks horizontal motion and blue marks dynamic geometry. Keep clear of the crosshair.
        int flamePixels = 0;
        int smokePixels = 0;
        for (int y = motion.getHeight() / 4; y < 3 * motion.getHeight() / 4; y++) {
            for (int x = motion.getWidth() / 3; x < 2 * motion.getWidth() / 3; x++) {
                int color = motion.getRGB(x, y);
                if (ARGB.red(color) > 16 && ARGB.blue(color) > 64) {
                    if (y < 7 * motion.getHeight() / 16) {
                        flamePixels++;
                    } else if (y > 9 * motion.getHeight() / 16) {
                        smokePixels++;
                    }
                }
            }
        }
        if (flamePixels == 0 || smokePixels == 0) {
            throw new AssertionError("Moving pixels in flame " + flamePixels + ", smoke " + smokePixels);
        }
    }

    /** Waves only move light around: lines of it on the floor of a pool, and less between them. */
    void caustics() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("450.5 -45 -10");
        // 3, 6 and 10 blocks deep.
        this.run("fill 440 -60 0 461 -50 14 sandstone");
        this.run("fill 441 -59 1 460 -50 13 water");
        this.run("fill 441 -59 1 446 -53 13 sandstone");
        this.run("fill 447 -59 1 453 -56 13 sandstone");
        this.goTo(NOON, "450.5 -46 -1.5 0 45");
        this.screenshot("caustics_pool");
        this.goTo(NOON, "448.5 -51.5 3.5 -20 45");
        this.screenshot("caustics_under_water");
        this.goTo(EARLY_MORNING, "459.5 -57.5 7 90 10");
        this.screenshot("caustics_low_sun");

        this.configure(config -> config.eyeAdaptationStrength = 0);
        this.checkCaustics("shallow", "443.5 -50.6 7.5 0 90");
        this.checkCaustics("deep", "457.5 -55.5 4 0 90");
        this.checkLowSun();
        this.checkCaveBehindFall();
        this.configure(config -> config.eyeAdaptationStrength = new SunflowerConfig().eyeAdaptationStrength);
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** They must show on the ground below a camera and leave it as bright as it is without them. */
    private void checkCaustics(String depth, String place) {
        this.goTo(NOON, place);
        BufferedImage lines = this.picture("caustics_" + depth);
        this.configure(config -> config.waterCaustics = false);
        BufferedImage even = this.picture("caustics_" + depth + "_off");
        this.configure(config -> config.waterCaustics = true);

        // The sun's mirror image wanders through the upper half with the waves.
        int height = lines.getHeight() / 2;
        Difference difference = this.difference(lines.getSubimage(0, height, lines.getWidth(), height),
                even.getSubimage(0, height, even.getWidth(), height), BLOCK_PIXELS);
        LOGGER.info("Caustics in {} water: {} of 255 of contrast, {} brighter", depth, difference.absolute(),
                difference.brighter());
        if (difference.absolute() < MIN_CAUSTICS || Math.abs(difference.brighter()) > MAX_CAUSTICS_LIGHT) {
            throw new AssertionError("Caustics in " + depth + " water change the light by " + difference);
        }
    }

    /** A low sun reaches the floor of a narrow pool only because the surface bends its light. */
    private void checkLowSun() {
        this.run("fill 463 -54 0 470 -50 14 sandstone");
        this.run("fill 464 -53 1 469 -50 13 water");
        this.goTo(EARLY_MORNING, "464.8 -52.9 7.5 90 85");
        BufferedImage bent = this.picture("caustics_narrow_pool");
        this.configure(config -> config.waterCaustics = false);
        BufferedImage straight = this.picture("caustics_narrow_pool_off");
        this.configure(config -> config.waterCaustics = true);

        Difference difference = this.difference(bent, straight, BLOCK_PIXELS);
        LOGGER.info("Low sun in a narrow pool: {} of 255 brighter", difference.brighter());
        if (difference.brighter() < MIN_LOW_SUNLIGHT) {
            throw new AssertionError("A low sun changes the floor of a narrow pool by " + difference);
        }
    }

    /** A cave below a river isn't in water. Whoever stands in the waterfall before it sees as much sun on its floor. */
    private void checkCaveBehindFall() {
        this.run("fill 446 -61 20 457 -53 30 stone_bricks");
        this.run("fill 447 -60 21 457 -56 29 air");
        this.run("fill 447 -54 21 457 -53 29 air");
        this.run("fill 447 -54 21 457 -54 29 water strict");
        this.run("fill 458 -60 21 458 -54 29 water strict");
        // Waves would show other parts of the cave in either picture.
        this.configure(config -> config.waterWaves = false);
        this.goTo(EARLY_MORNING, "458.5 -60 25.5 90 20");
        BufferedImage bent = this.picture("caustics_cave_behind_fall");
        this.configure(config -> config.waterCaustics = false);
        BufferedImage straight = this.picture("caustics_cave_behind_fall_off");
        this.configure(config -> {
            config.waterCaustics = true;
            config.waterWaves = true;
        });

        Difference difference = this.difference(bent, straight, BLOCK_PIXELS);
        LOGGER.info("Sun behind a waterfall: {} of 255 brighter", difference.brighter());
        if (difference.brighter() < -MAX_CAVE_SHADE) {
            throw new AssertionError("The bend of light in water changes a cave without water by " + difference);
        }
    }

    /** Lamps over, in and beside a lake, behind coloured windows that it reflects, and next to ice and slime. */
    void lampsOnWaterAndGlass() {
        this.run("gamemode spectator @a");
        this.visit("500.5 -50 0");
        this.run("fill 480 -61 0 520 -61 30 grass_block");
        this.run("fill 484 -64 4 516 -61 26 water");
        this.run("setblock 508 -64 10 glowstone");
        this.run("fill 498 -64 12 498 -61 12 oak_fence[waterlogged=true]");
        this.run("setblock 498 -60 12 lantern");
        this.run("setblock 488 -60 3 soul_lantern");
        // A house with lamps behind its windows.
        this.run("fill 492 -60 28 504 -55 36 spruce_planks hollow");
        this.run("fill 494 -59 28 496 -57 28 red_stained_glass");
        this.run("fill 500 -59 28 502 -57 28 light_blue_stained_glass");
        this.run("setblock 495 -60 31 lantern");
        this.run("setblock 501 -60 31 lantern");
        // Clear blocks between walls of different colors.
        this.run("fill 524 -61 0 540 -61 12 white_concrete");
        this.run("fill 524 -60 12 531 -55 12 red_concrete");
        this.run("fill 532 -60 12 540 -55 12 lime_concrete");
        this.run("fill 524 -54 0 540 -54 12 stone");
        this.run("fill 526 -60 8 528 -58 10 blue_ice");
        this.run("fill 526 -60 6 527 -59 7 packed_ice");
        this.run("fill 531 -60 8 532 -59 9 slime_block");
        this.run("fill 535 -60 8 536 -59 9 honey_block");
        this.run("fill 538 -60 8 538 -58 10 red_stained_glass");
        this.run("setblock 530 -60 6 lantern");
        this.run("setblock 534 -60 6 lantern");

        this.goTo(NIGHT, "500.5 -58 -2.5 0 12");
        this.screenshot("lake_lanterns_night");
        this.goTo(NIGHT, "508.5 -57 4.5 0 45");
        this.screenshot("lake_glowstone_night");
        this.goTo(NIGHT, "532.5 -58.5 1.5 0 8");
        this.screenshot("clear_blocks_lanterns");
        this.configure(config -> config.translucentLight = false);
        this.screenshot("clear_blocks_vanilla_light");
        this.configure(config -> config.translucentLight = true);
        this.run("gamemode creative @a");
    }

    /** Two windows of the same glass from inside, with a wall behind both. Only one is in the sun and glows. */
    void sunThroughWindows() {
        this.run("gamemode spectator @a");
        this.visit("560.5 -59.6 6.5 -90 0");
        this.run("fill 556 -61 0 570 -55 13 white_concrete hollow");
        this.run("fill 570 -59 2 570 -57 4 red_stained_glass");
        this.run("fill 570 -59 9 570 -57 11 red_stained_glass");
        this.run("fill 570 -59 6 570 -57 7 ice");
        this.run("fill 580 -60 -8 580 -54 21 stone");
        // The sun is in the south-east.
        this.run("fill 582 -60 13 582 -30 40 stone");
        this.goTo(MORNING, "560.5 -59.6 6.5 -90 0");
        BufferedImage picture = this.picture("windows_sun");
        this.run("gamemode creative @a");

        int width = picture.getWidth();
        int top = 23 * picture.getHeight() / 50;
        double sunny = this.blockMean(picture, 37 * width / 100, top, RED_SHIFT, WINDOW_PIXELS);
        double shaded = this.blockMean(picture, 62 * width / 100, top, RED_SHIFT, WINDOW_PIXELS);
        LOGGER.info("Stained glass is {} of 255 red with the sun behind it and {} in shadow", sunny, shaded);
        if (sunny < shaded + MIN_GLOW) {
            throw new AssertionError("The sun doesn't shine through stained glass: " + sunny + " and " + shaded);
        }
    }
}
