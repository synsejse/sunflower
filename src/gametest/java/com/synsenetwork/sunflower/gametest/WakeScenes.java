package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** A boat that crosses a pool past a pier, and a pig that falls into it. */
final class WakeScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final String BOAT = "@e[type=oak_boat]";
    private static final String DISPLAY = "@e[type=block_display]";
    private static final double BOAT_BLOCKS_PER_TICK = 0.3;
    private static final int BOAT_TICKS = 50;
    /** The pig falls for a third of them. */
    private static final int SPLASH_TICKS = 30;
    private static final int BLOCK_PIXELS = 8;
    /** How much brighter of 255 the foam behind the boat is than calm water, even where its patches are thin. */
    private static final double MIN_FOAM = 10;
    /** By how much of 255 the water next to its wake may differ from calm water. */
    private static final double MAX_CHANGE = 25;

    WakeScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void pool() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("2120 -50 0");
        this.run("fill 2096 -64 -24 2143 -61 23 water");
        this.run("fill 2116 -64 -5 2121 -60 -3 stone_bricks");
        this.run("summon oak_boat 2104 -60.4 2 {Rotation:[-90f,0f]}");
        // Displays have no size, so one that glides by over the water must not stir it.
        this.run("summon block_display 2104 -60.05 7 {block_state:{id:\"minecraft:lantern\"}}");

        this.goTo(MORNING, "2110.5 -57.7 3 -90 22");
        BufferedImage calm = this.picture("wakes_calm");
        this.driveBoat();
        BufferedImage waves = this.picture(this.screenshotNow("wakes_behind"));
        this.checkFoam(calm, waves);

        this.goTo(MORNING, "2113 -57 10 200 25");
        this.driveBoat();
        this.screenshotNow("wakes_beside");
        this.goTo(NIGHT, "2113 -57 10 200 25");
        this.driveBoat();
        this.screenshotNow("wakes_night");
        this.goTo(MORNING, "2114 -63 6 180 -10");
        this.driveBoat();
        this.screenshotNow("wakes_from_below");

        this.goTo(MORNING, "2130.5 -58.5 14 180 22");
        this.settle();
        this.run("summon pig 2130.5 -56 10");
        this.context.waitTicks(SPLASH_TICKS);
        this.screenshotNow("wakes_splash");

        this.run("kill " + BOAT);
        this.run("kill " + DISPLAY);
        this.run("kill @e[type=pig]");
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** From one end of the pool to the pier, with calm water before it. */
    private void driveBoat() {
        this.run("tp " + BOAT + " 2104 -60.4 2");
        this.settle();
        for (int tick = 1; tick <= BOAT_TICKS; tick++) {
            double x = 2104 + tick * BOAT_BLOCKS_PER_TICK;
            this.run(String.format(Locale.ROOT, "tp %s %.2f -60.4 2", BOAT, x));
            this.run(String.format(Locale.ROOT, "tp %s %.2f -60.05 7", DISPLAY, x));
            this.context.waitTick();
        }
    }

    private void checkFoam(BufferedImage calm, BufferedImage waves) {
        // Close to the boat: foam fades by the clock, and ticks can take long here.
        double foam = this.brighter(waves, calm, 39, 62);
        double beside = this.brighter(waves, calm, 82, 65);
        LOGGER.info("The water behind a boat is {} of 255 brighter than calm water, and {} beside it", foam, beside);
        if (foam < MIN_FOAM) {
            throw new AssertionError("There is no foam behind a boat, only a difference of " + foam);
        }
        if (Math.abs(beside) > MAX_CHANGE) {
            throw new AssertionError("Calm water changed by " + beside);
        }
    }

    /** By how much of 255 one picture is brighter in a part of it, from its left and top edge in percent. */
    private double brighter(BufferedImage picture, BufferedImage other, int leftPercent, int topPercent) {
        int left = picture.getWidth() * leftPercent / 100;
        int top = picture.getHeight() * topPercent / 100;
        int width = picture.getWidth() * 12 / 100;
        int height = picture.getHeight() * 25 / 100;
        return this.difference(picture.getSubimage(left, top, width, height),
                other.getSubimage(left, top, width, height), BLOCK_PIXELS).brighter();
    }
}
