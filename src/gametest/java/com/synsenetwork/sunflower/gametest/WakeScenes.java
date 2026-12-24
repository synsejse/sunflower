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
    private static final double BOAT_BLOCKS_PER_TICK = 0.3;
    private static final int BOAT_TICKS = 50;
    /** The pig falls for a third of them. */
    private static final int SPLASH_TICKS = 30;
    private static final int BLOCK_PIXELS = 8;
    /** How much brighter of 255 the foam behind the boat is than calm water, at least. */
    private static final double MIN_FOAM = 20;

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
        this.run("kill @e[type=pig]");
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** From one end of the pool to the pier, with calm water before it. */
    private void driveBoat() {
        this.run("tp " + BOAT + " 2104 -60.4 2");
        this.settle();
        for (int tick = 1; tick <= BOAT_TICKS; tick++) {
            this.run(String.format(Locale.ROOT, "tp %s %.2f -60.4 2", BOAT, 2104 + tick * BOAT_BLOCKS_PER_TICK));
            this.context.waitTick();
        }
    }

    private void checkFoam(BufferedImage calm, BufferedImage waves) {
        int left = waves.getWidth() * 37 / 100;
        int top = waves.getHeight() * 70 / 100;
        int width = waves.getWidth() * 12 / 100;
        int height = waves.getHeight() * 25 / 100;
        Difference foam = this.difference(waves.getSubimage(left, top, width, height),
                calm.getSubimage(left, top, width, height), BLOCK_PIXELS);
        LOGGER.info("The water behind a boat is {} of 255 brighter than calm water", foam.brighter());
        if (foam.brighter() < MIN_FOAM) {
            throw new AssertionError("There is no foam behind a boat: " + foam);
        }
    }
}
