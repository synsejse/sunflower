package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** Light in the air: shafts through a waving canopy, and the glow of a lamp that has to stay in its house. */
final class CanopyScenes extends SceneGroup {
    /** Successive pictures of the shafts, to see how much they flicker as the leaves move. */
    private static final int PICTURES = 8;
    private static final double MAX_BRIGHTNESS_RATIO = 1.25;
    /** Of 255, for what a torch below a roof may add to the air above it. */
    private static final double MAX_LEAK = 1;
    private static final int ROOF_PIXELS = 160;
    private static final int RED_SHIFT = 16;

    CanopyScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void underLeaves() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("530.5 119 400.5 0 -7");
        this.run("fill 504 131 385 556 131 450 oak_leaves[persistent=true]");
        this.run("fill 525 131 385 527 131 450 air");
        this.run("fill 534 131 385 539 131 450 stone");
        this.run("fill 504 107 428 556 130 428 gray_concrete");
        this.run("time set " + NOON);

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.coloredLightFog = true;
            config.debugView = DebugView.VOLUMETRICS;
        });
        for (int i = 0; i < PICTURES; i++) {
            this.screenshot("shafts_canopy_" + i);
            this.context.waitTicks(2);
        }

        // An empty glow grid and no glow grid should give the same daylight.
        double withGlow = this.shaftBrightness("shafts_with_glow_grid");
        this.configure(config -> config.coloredLightFog = false);
        double withoutGlow = this.shaftBrightness("shafts_without_glow_grid");
        if (Math.min(withGlow, withoutGlow) <= 0
                || Math.max(withGlow, withoutGlow) > MAX_BRIGHTNESS_RATIO * Math.min(withGlow, withoutGlow)) {
            throw new AssertionError("Shaft brightness with and without colored fog: " + withGlow + ", " + withoutGlow);
        }
        this.configure(config -> config.debugView = DebugView.NONE);
        this.screenshot("shafts_canopy");

        this.configure(config -> {
            config.coloredLightFog = defaults.coloredLightFog;
        });
        this.toggleHud();
    }

    /** The cells of the grid are larger than a roof is thick. */
    void glowUnderRoof() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.configure(config -> config.debugView = DebugView.VOLUMETRICS);
        this.goTo(NIGHT, "560.5 164 400.5 180 50");
        this.run("fill 554 150 382 566 155 394 oak_planks hollow");
        double dark = this.roofGlow("glow_under_roof_dark");
        this.run("setblock 560 154 388 glowstone");
        double lit = this.roofGlow("glow_under_roof");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.toggleHud();
        if (lit > dark + MAX_LEAK) {
            throw new AssertionError("The glow of a lamp makes the air above its roof " + lit + " bright, not " + dark);
        }
    }

    /** Mean red of the middle of the picture. */
    private double roofGlow(String name) {
        BufferedImage picture = this.picture(name);
        return this.blockMean(picture, (picture.getWidth() - ROOF_PIXELS) / 2, (picture.getHeight() - ROOF_PIXELS) / 2,
                RED_SHIFT, ROOF_PIXELS);
    }

    /** The middle of the wall stays clear of the sky and the moving silhouette of the canopy. */
    private double shaftBrightness(String name) {
        BufferedImage picture = this.picture(name);
        long sum = 0;
        int count = 0;
        for (int y = picture.getHeight() / 2; y < picture.getHeight() * 3 / 4; y++) {
            for (int x = picture.getWidth() / 3; x < picture.getWidth() * 2 / 3; x++) {
                sum += ARGB.green(picture.getRGB(x, y));
                count++;
            }
        }
        return (double) sum / count;
    }
}
