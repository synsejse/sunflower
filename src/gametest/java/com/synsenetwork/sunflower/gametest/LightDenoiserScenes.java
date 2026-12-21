package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.LightDenoiser;
import com.synsenetwork.sunflower.client.nrd.NrdMethod;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** Switches the light denoiser in a room lit by lamps of different colors. */
final class LightDenoiserScenes extends SceneGroup {
    /** NRD starts with empty images after every switch. */
    private static final int SETTLE_TICKS = 60;
    /** A change of filter can soften the shadows. A missing channel or a wrong color space changes much more. */
    private static final float MAX_BRIGHTNESS_CHANGE = 0.15f;

    LightDenoiserScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** The default, the other denoiser with both signals and each on its own, then back without leaving the world. */
    void switchWhilePlaying() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NIGHT, "1250.5 -57 -4.5 0 12", 40);
        this.run("fill 1241 -61 -7 1259 -53 12 stone_bricks hollow");
        this.run("fill 1242 -61 -6 1258 -61 11 polished_andesite");
        this.run("fill 1247 -60 4 1247 -54 4 quartz_pillar");
        this.run("fill 1253 -60 4 1253 -54 4 quartz_pillar");
        this.run("setblock 1246 -60 3 soul_lantern");
        this.run("setblock 1254 -60 3 lantern");
        this.run("setblock 1250 -60 8 redstone_torch");
        this.context.waitTicks(SETTLE_TICKS);
        this.checkMethod(NrdMethod.RELAX_DIFFUSE_SPECULAR);
        int[] relax = this.averageColor(this.picture("denoiser_relax"));

        this.configure(config -> config.lightDenoiser = LightDenoiser.REBLUR);
        this.context.waitTicks(SETTLE_TICKS);
        this.checkMethod(NrdMethod.REBLUR_DIFFUSE_SPECULAR);
        int[] reblur = this.averageColor(this.picture("denoiser_reblur"));
        for (int channel = 0; channel < relax.length; channel++) {
            if (relax[channel] == 0 || Math.abs(reblur[channel] - relax[channel])
                    > relax[channel] * MAX_BRIGHTNESS_CHANGE) {
                throw new AssertionError("REBLUR averages " + reblur[0] + " " + reblur[1] + " " + reblur[2]
                        + ", RELAX " + relax[0] + " " + relax[1] + " " + relax[2]);
            }
        }

        // All four views have to decode the same light as the finished picture, even when bypassing NRD.
        for (DebugView view : new DebugView[]{DebugView.DIFFUSE_GI, DebugView.SPECULAR_GI, DebugView.NOISY_DIFFUSE,
                DebugView.NOISY_SPECULAR}) {
            this.configure(config -> config.debugView = view);
            this.screenshot("denoiser_reblur_" + view.name().toLowerCase(Locale.ROOT));
        }
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.denoiseSpecular = false;
        });
        this.checkMethod(NrdMethod.REBLUR_DIFFUSE);
        this.screenshot("denoiser_reblur_diffuse_only");
        this.configure(config -> {
            config.denoiseSpecular = true;
            config.denoiseDiffuse = false;
        });
        this.checkMethod(NrdMethod.REBLUR_SPECULAR);
        this.screenshot("denoiser_reblur_specular_only");

        this.configure(config -> config.lightDenoiser = LightDenoiser.RELAX);
        this.checkMethod(NrdMethod.RELAX_SPECULAR);
        this.configure(config -> {
            config.denoiseDiffuse = true;
            config.denoiseSpecular = false;
        });
        this.checkMethod(NrdMethod.RELAX_DIFFUSE);
        this.configure(config -> config.denoiseSpecular = true);
        this.checkMethod(NrdMethod.RELAX_DIFFUSE_SPECULAR);
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private void checkMethod(NrdMethod method) {
        String report = this.context.computeOnClient(client -> SunflowerRenderer.instance().deviceReport().shareable());
        if (!report.contains("(" + method.label + " + SIGMA)")) {
            throw new AssertionError("Expected NRD to run " + method + " alongside SIGMA.\n" + report);
        }
    }

    /** Red, green and blue from 0 to 255. */
    private int[] averageColor(BufferedImage picture) {
        long[] sums = new long[3];
        for (int y = 0; y < picture.getHeight(); y++) {
            for (int x = 0; x < picture.getWidth(); x++) {
                int color = picture.getRGB(x, y);
                sums[0] += ARGB.red(color);
                sums[1] += ARGB.green(color);
                sums[2] += ARGB.blue(color);
            }
        }
        long pixels = (long) picture.getWidth() * picture.getHeight();
        return new int[]{(int) (sums[0] / pixels), (int) (sums[1] / pixels), (int) (sums[2] / pixels)};
    }
}
