package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** A lake of lava between basalt, where it has cooled in places. */
final class LavaScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final int BLOCK_PIXELS = 16;
    /** Of 255, on average over the lake. */
    private static final double MIN_CHANGE = 4;

    LavaScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void lake() {
        String view = "2240.5 -44 -52.5 0 22";
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("2240.5 -44 -20.5");
        this.run("fill 2192 -61 -48 2288 -61 48 lava");
        this.run("fill 2192 -60 -49 2288 -60 -49 basalt");
        this.run("fill 2248 -62 -30 2253 -57 -26 basalt");
        this.run("fill 2222 -62 -8 2230 -54 0 blackstone");

        this.goTo(NIGHT, view);
        BufferedImage crust = this.picture("lava_lake");
        this.configure(config -> config.lavaCrust = false);
        BufferedImage molten = this.picture("lava_lake_no_crust");
        this.configure(config -> config.lavaCrust = true);
        this.checkCrust(this.difference(crust, molten, BLOCK_PIXELS).absolute());

        this.goTo(NIGHT, "2240.5 -58.4 -48.5 0 12");
        this.screenshot("lava_lake_shore");
        this.goTo(MORNING, view);
        this.screenshot("lava_lake_morning");

        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private void checkCrust(double change) {
        LOGGER.info("Its crust changes the lava lake by {} of 255", change);
        if (change < MIN_CHANGE) {
            throw new AssertionError("Lava has no crust: it changes the picture by " + change + " of 255");
        }
    }
}
