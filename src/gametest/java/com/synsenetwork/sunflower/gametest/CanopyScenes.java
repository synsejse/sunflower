package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** Shafts through a waving canopy, with a strip of solid roof and an open gap beside it. */
final class CanopyScenes extends SceneGroup {
    /** Successive pictures of the shafts, to see how much they flicker as the leaves move. */
    private static final int PICTURES = 8;
    private static final int CANOPY_SETTLE_TICKS = 400;
    private static final double MAX_BRIGHTNESS_RATIO = 1.25;

    CanopyScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void underLeaves() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NOON, "530.5 119 400.5 0 -7", 60);
        this.run("fill 504 131 385 556 131 450 oak_leaves[persistent=true]");
        this.run("fill 525 131 385 527 131 450 air");
        this.run("fill 534 131 385 539 131 450 stone");
        this.run("fill 504 107 428 556 130 428 gray_concrete");
        // LightshaftSense needs time to respond to the roof before the pictures.
        this.context.waitTicks(CANOPY_SETTLE_TICKS);

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.lightshaftSmoke = false;
            config.coloredLightFog = true;
            config.debugView = DebugView.VOLUMETRICS;
        });
        this.context.waitTicks(20);
        for (int i = 0; i < PICTURES; i++) {
            this.screenshot("shafts_canopy_" + i);
            this.context.waitTicks(2);
        }

        // An empty glow grid and no glow grid should give the same daylight.
        double withGlow = this.shaftBrightness("shafts_with_glow_grid");
        this.configure(config -> config.coloredLightFog = false);
        this.context.waitTicks(20);
        double withoutGlow = this.shaftBrightness("shafts_without_glow_grid");
        if (Math.min(withGlow, withoutGlow) <= 0
                || Math.max(withGlow, withoutGlow) > MAX_BRIGHTNESS_RATIO * Math.min(withGlow, withoutGlow)) {
            throw new AssertionError("Shaft brightness with and without colored fog: " + withGlow + ", " + withoutGlow);
        }
        this.configure(config -> config.debugView = DebugView.NONE);
        this.screenshot("shafts_canopy");

        this.configure(config -> {
            config.lightshaftSmoke = defaults.lightshaftSmoke;
            config.coloredLightFog = defaults.coloredLightFog;
        });
        this.toggleHud();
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
