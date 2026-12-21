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

/** How both denoisers handle the colors of lamps and the edges of backlit grass and platforms. */
final class LightDenoiserScenes extends SceneGroup {
    /** NRD starts with empty images after every switch. */
    private static final int SETTLE_TICKS = 60;
    /** A change of filter can soften the shadows. A missing channel or a wrong color space changes much more. */
    private static final float MAX_BRIGHTNESS_CHANGE = 0.15f;
    /** In the view depth picture, 25 blocks away is half white. The two rows start 12 and 36 blocks away. */
    private static final int NEAR_SURFACE = 128;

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

    /** Two patches of grass at eye level, 24 blocks apart. Only the far one is in range of the lamps. */
    void grassAgainstLight() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NIGHT, "1360.5 -60 0.5 0 0", 40);
        this.run("setblock 1360 -60 12 moss_block");
        this.run("setblock 1360 -59 12 short_grass");
        this.run("fill 1358 -60 36 1362 -60 38 moss_block");
        this.run("fill 1358 -59 36 1362 -59 38 short_grass");
        this.run("fill 1358 -57 36 1362 -57 38 glowstone");
        this.context.waitTicks(SETTLE_TICKS);

        this.checkSeparation("grass", 49, 51);
    }

    /** At a shallow angle the tops line up within a few pixels despite the gap between platforms. */
    void separatedPlatforms() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NIGHT, "1450.5 -60 0.5 0 0", 40);
        this.run("fill 1444 -60 12 1456 -60 17 stone");
        this.run("fill 1432 -60 36 1468 -60 51 stone");
        this.run("fill 1432 -57 36 1468 -57 51 glowstone");
        this.context.waitTicks(SETTLE_TICKS);

        this.checkSeparation("platform", 50, 54);
    }

    /** Hold the view still between pictures. With indirect light off the diffuse image shows only lamp light. */
    private void checkSeparation(String name, int topPercent, int bottomPercent) {
        this.run("tick freeze");
        try {
            this.configure(config -> {
                config.frameWarp = false;
                config.taa = false;
                config.fxaa = false;
                config.debugView = DebugView.VIEW_Z;
            });
            BufferedImage depth = this.picture(name + "_depth");
            double previous = -1;
            for (LightDenoiser denoiser : LightDenoiser.values()) {
                this.configure(config -> {
                    config.lightDenoiser = denoiser;
                    config.diffuseGi = false;
                    config.debugView = DebugView.DIFFUSE_GI;
                });
                this.context.waitTicks(SETTLE_TICKS);
                this.checkMethod(switch (denoiser) {
                    case RELAX -> NrdMethod.RELAX_DIFFUSE_SPECULAR;
                    case REBLUR -> NrdMethod.REBLUR_DIFFUSE_SPECULAR;
                });
                String shot = name + "_" + denoiser.name().toLowerCase(Locale.ROOT);
                double direct = this.foregroundRed(depth, this.picture(shot), topPercent, bottomPercent);
                // Allow one step of red per pixel for rounding.
                if (direct > 1) {
                    throw new AssertionError(String.format(Locale.ROOT,
                            "%s spreads lamp light onto %s outside its range (mean red %.1f/255)",
                            denoiser, name, direct));
                }

                // Sky misses have a long hit distance. They must not carry the lamps across the gap.
                this.configure(config -> config.diffuseGi = true);
                this.context.waitTicks(SETTLE_TICKS);
                double lit = this.foregroundRed(depth, this.picture(shot + "_gi"), topPercent, bottomPercent);
                if (previous >= 0 && Math.abs(lit - previous) > Math.max(1, previous * MAX_BRIGHTNESS_CHANGE)) {
                    throw new AssertionError(String.format(Locale.ROOT,
                            "%s foreground differs between denoisers (mean red %.1f and %.1f/255)",
                            name, previous, lit));
                }
                previous = lit;
                this.configure(config -> config.debugView = DebugView.NONE);
                this.screenshot(shot + "_picture");
            }
        } finally {
            this.run("tick unfreeze");
            this.configure(config -> {
                config.debugView = DebugView.NONE;
                config.diffuseGi = true;
                config.frameWarp = true;
                config.taa = true;
                config.fxaa = true;
                config.lightDenoiser = LightDenoiser.RELAX;
            });
            this.toggleHud();
            this.run("gamemode creative @a");
        }
    }

    /** Depth separates the foreground from the lit surface behind it in the middle of the picture. */
    private double foregroundRed(BufferedImage depth, BufferedImage light, int topPercent, int bottomPercent) {
        int nearPixels = 0;
        int nearLight = 0;
        boolean litBehind = false;
        for (int y = depth.getHeight() * topPercent / 100; y < depth.getHeight() * bottomPercent / 100; y++) {
            for (int x = depth.getWidth() * 48 / 100; x < depth.getWidth() * 52 / 100; x++) {
                int shade = ARGB.red(depth.getRGB(x, y));
                int red = ARGB.red(light.getRGB(x, y));
                if (shade >= NEAR_SURFACE) {
                    nearPixels++;
                    nearLight += red;
                } else if (shade > 0 && red > 0) {
                    litBehind = true;
                }
            }
        }
        if (nearPixels == 0 || !litBehind) {
            throw new AssertionError("Expected a foreground against a lit background");
        }
        return (double) nearLight / nearPixels;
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
