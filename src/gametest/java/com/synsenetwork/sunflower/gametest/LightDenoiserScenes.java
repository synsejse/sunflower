package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.nrd.NrdMethod;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** How RELAX handles each signal on its own, and the edges of backlit grass and platforms. */
final class LightDenoiserScenes extends SceneGroup {
    /** NRD starts with empty images after every switch. */
    private static final int SETTLE_TICKS = 60;
    /** In the view depth picture, 25 blocks away is half white. The two rows start 12 and 36 blocks away. */
    private static final int NEAR_SURFACE = 128;

    LightDenoiserScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Both signals, each on its own, then both again without leaving the world. */
    void signalsOnTheirOwn() {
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
        this.screenshot("denoiser_both");

        this.configure(config -> config.denoiseSpecular = false);
        this.context.waitTicks(SETTLE_TICKS);
        this.checkMethod(NrdMethod.RELAX_DIFFUSE);
        this.screenshot("denoiser_diffuse_only");

        this.configure(config -> {
            config.denoiseSpecular = true;
            config.denoiseDiffuse = false;
        });
        this.context.waitTicks(SETTLE_TICKS);
        this.checkMethod(NrdMethod.RELAX_SPECULAR);
        this.screenshot("denoiser_specular_only");

        this.configure(config -> config.denoiseDiffuse = true);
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
            this.configure(config -> {
                config.diffuseGi = false;
                config.debugView = DebugView.DIFFUSE_GI;
            });
            this.context.waitTicks(SETTLE_TICKS);
            double direct = this.foregroundRed(depth, this.picture(name + "_lamps"), topPercent, bottomPercent);
            // Allow one step of red per pixel for rounding.
            if (direct > 1) {
                throw new AssertionError(String.format(Locale.ROOT,
                        "Lamp light spreads onto %s outside its range (mean red %.1f/255)", name, direct));
            }

            // Sky misses have a long hit distance. They must not carry the lamps across the gap.
            this.configure(config -> config.diffuseGi = true);
            this.context.waitTicks(SETTLE_TICKS);
            this.screenshot(name + "_gi");
            this.configure(config -> config.debugView = DebugView.NONE);
            this.screenshot(name + "_picture");
        } finally {
            this.run("tick unfreeze");
            this.configure(config -> {
                config.debugView = DebugView.NONE;
                config.diffuseGi = true;
                config.frameWarp = true;
                config.taa = true;
                config.fxaa = true;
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
}
