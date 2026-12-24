package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** Water that falls off a cliff into a lake, and down some steps beside it. */
final class WaterfallScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final String FRONT = "2012.5 -54 0 90 3";
    private static final int STEPS = 7;
    private static final int BLOCK_PIXELS = 8;
    /** How much brighter of 255 white water is than clear water, at least, after a fall of about ten blocks. */
    private static final double MIN_WHITENING = 15;

    WaterfallScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void cliff() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("2012.5 -46 0");
        this.run("fill 1984 -60 -12 1996 -46 11 stone");
        this.run("fill 1997 -64 -12 2010 -61 20 water");
        // A cave behind the fall, where a lamp shines through it.
        this.run("fill 1991 -60 -2 1996 -57 1 air");
        this.run("setblock 1992 -60 0 lantern");
        // Every block in the state that the game would let it flow into, so that there is nothing to wait for.
        this.run("fill 1987 -46 -3 1996 -46 2 water");
        this.run("fill 1997 -46 -3 1997 -46 2 water[level=1]");
        this.run("fill 1997 -60 -3 1997 -47 2 water[level=8]");
        this.steps();

        this.goTo(MORNING, FRONT);
        this.screenshot("waterfall_morning");
        this.goTo(MORNING, "2003.5 -59.3 -7.5 40 -15");
        this.screenshot("waterfall_from_below");
        this.goTo(MORNING, "2002 -57.5 0 90 40");
        this.screenshot("waterfall_landing");
        this.goTo(MORNING, "1993.5 -58.4 0 -90 0");
        this.screenshot("waterfall_from_cave");
        this.goTo(MORNING, "2004.5 -54 17.5 90 20");
        this.screenshot("waterfall_steps");
        this.goTo(MORNING, "2060 -48 0 90 3");
        this.screenshot("waterfall_far");
        this.goTo(NIGHT, FRONT);
        this.screenshot("waterfall_night");
        this.checkWhitening();

        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** A brook that falls one block at a time. */
    private void steps() {
        for (int step = 0; step < STEPS; step++) {
            int x = 1990 + step;
            int ground = -53 - step;
            this.run("fill %1$d -60 15 %1$d %2$d 19 stone".formatted(x, ground + 2));
            this.run("fill %1$d %2$d 16 %1$d %2$d 18 water[level=1]".formatted(x, ground + 2));
            this.run("fill %1$d %2$d 16 %1$d %2$d 18 water%3$s"
                    .formatted(x, ground + 1, step == 0 ? "" : "[level=8]"));
        }
        this.run("fill 1997 -58 16 1997 -58 18 water[level=1]");
        this.run("fill 1997 -60 16 1997 -59 18 water[level=8]");
    }

    /** Water must get whiter on its way down, and still be clear at the top. */
    private void checkWhitening() {
        this.configure(config -> config.eyeAdaptation = false);
        this.goTo(MORNING, FRONT);
        BufferedImage white = this.picture("waterfall_white");
        this.configure(config -> config.waterFoam = false);
        BufferedImage clear = this.picture("waterfall_clear");
        this.configure(config -> {
            config.waterFoam = true;
            config.eyeAdaptation = new SunflowerConfig().eyeAdaptation;
        });

        double top = this.whitening(white, clear, 25);
        double bottom = this.whitening(white, clear, 60);
        LOGGER.info("The waterfall is {} of 255 brighter than clear water at its top and {} further down", top, bottom);
        if (bottom < MIN_WHITENING || top > bottom / 2) {
            throw new AssertionError("The waterfall whitens by %.1f at its top and by %.1f further down"
                    .formatted(top, bottom));
        }
    }

    /** @param height of a strip in the middle of the fall, in percent of the picture from its top */
    private double whitening(BufferedImage white, BufferedImage clear, int height) {
        int width = white.getWidth() / 8;
        int left = (white.getWidth() - width) / 2;
        int top = white.getHeight() * height / 100;
        int rows = white.getHeight() / 20;
        return this.difference(white.getSubimage(left, top, width, rows), clear.getSubimage(left, top, width, rows),
                BLOCK_PIXELS).brighter();
    }
}
