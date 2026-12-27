package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/** Water that falls off a cliff into a lake, and down some steps beside it. */
final class WaterfallScenes extends SceneGroup {
    private static final String FRONT = "2012.5 -54 0 90 3";
    private static final int STEPS = 7;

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
}
