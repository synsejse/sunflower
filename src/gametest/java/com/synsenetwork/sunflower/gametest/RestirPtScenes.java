package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** A hall that gets all of its light from the sun on one patch of its floor, with and without ReSTIR PT. */
final class RestirPtScenes extends SceneGroup {
    /** Daylight from before there were walls takes that long to fade from one bounce to the next. */
    private static final int FADE_TICKS = 200;
    private static final int SETTLE_TICKS = 60;
    /** Sharing paths must not change how bright their light is. */
    private static final double MAX_DIFFERENCE = 0.05;

    RestirPtScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void sunlitHall() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NOON, "1550.5 -57 -4.5 0 12", 40);
        this.run("fill 1541 -61 -7 1559 -52 14 smooth_quartz hollow");
        this.run("fill 1541 -60 -6 1541 -53 13 red_concrete");
        this.run("fill 1559 -60 -6 1559 -53 13 blue_concrete");
        this.run("fill 1547 -60 6 1547 -53 6 polished_andesite");
        this.run("fill 1554 -60 5 1555 -58 6 iron_block");
        this.run("fill 1549 -52 8 1552 -52 11 air");
        // The light on the floor drifts with the clouds.
        this.configure(config -> config.clouds = false);
        this.context.waitTicks(FADE_TICKS);

        double alone = this.light("paths_alone");
        this.configure(config -> config.restirPt = true);
        double shared = this.light("paths_shared");

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.restirPt = defaults.restirPt;
            config.clouds = defaults.clouds;
        });
        this.toggleHud();
        this.run("gamemode creative @a");
        if (Math.abs(shared / alone - 1) > MAX_DIFFERENCE) {
            throw new AssertionError(String.format(Locale.ROOT,
                    "Shared paths give a mean light of %.1f/255 instead of %.1f", shared, alone));
        }
    }

    /** The mean of the indirect light in the picture. */
    private double light(String name) {
        this.context.waitTicks(SETTLE_TICKS);
        this.screenshot(name);
        this.configure(config -> config.debugView = DebugView.DIFFUSE_GI);
        BufferedImage picture = this.picture(name + "_diffuse");
        this.configure(config -> config.debugView = DebugView.NONE);

        long sum = 0;
        for (int y = 0; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                sum += ARGB.green(picture.getRGB(x, y));
            }
        }
        return (double) sum / (picture.getWidth() * picture.getHeight());
    }
}
