package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;

import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;

/** Scenes that share a theme, each in its own part of the world, with the means to set them up and look at them. */
abstract class SceneGroup {
    static final Path SCREENSHOTS = Path.of(System.getProperty("sunflower.screenshotDir"));

    /** Enough for colors that follow the biome, too. */
    private static final int ARRIVAL_TICKS = 40;
    private static final int QUIET_TICKS = 20;
    private static final int MAX_LOADING_TICKS = 260;

    static final int DAY_TICKS = 24000;
    static final int SUNRISE = 23600;
    static final int EARLY_MORNING = 900;
    static final int MORNING = 1950;
    static final int NOON = 6000;
    static final int GOLDEN_HOUR = 12450;
    static final int SUNSET = 12700;
    static final int DUSK = 13300;
    static final int NIGHT = 18000;

    final ClientGameTestContext context;
    private final TestSingleplayerContext world;

    SceneGroup(ClientGameTestContext context, TestSingleplayerContext world) {
        this.context = context;
        this.world = world;
    }

    final void run(String command) {
        this.world.getServer().runCommand(command);
    }

    final void toggleHud() {
        this.context.runOnClient(client -> client.gui.hud.toggle());
    }

    final void reloadShaders() {
        this.context.getInput().pressKey(InputConstants.KEY_F10);
        this.context.waitTicks(20);
    }

    /** Changes settings as the settings screen does, live, and waits for the picture to settle. */
    final void configure(Consumer<SunflowerConfig> change) {
        this.context.runOnClient(client -> change.accept(SunflowerConfig.HANDLER.instance()));
        this.context.waitTicks(10);
    }

    /**
     * The diffuse light alone with and without ReSTIR GI, which must be as bright but less noisy, and the whole picture
     * without. Darker than usual, so that bright dots aren't cut off, and not denoised, which would hide the noise.
     */
    final void restirGiShots(String name) {
        this.configure(config -> {
            config.debugView = DebugView.DIFFUSE_GI;
            config.exposure = 0.5F;
            config.denoiseDiffuse = false;
        });
        this.screenshot(name + "_restir_gi");
        this.configure(config -> config.restirGi = false);
        this.screenshot(name + "_raw_gi");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.exposure = new SunflowerConfig().exposure;
        });
        this.screenshot(name + "_raw_gi_lit");
        this.configure(config -> {
            config.restirGi = true;
            config.denoiseDiffuse = true;
        });
    }

    /** The picture and both kinds of light without the denoiser, and the light with it, which must be as bright. */
    final void denoiserShots(String name) {
        for (boolean denoises : new boolean[]{false, true}) {
            this.configure(config -> {
                config.denoiseDiffuse = denoises;
                config.denoiseSpecular = denoises;
            });
            String suffix = denoises ? "_denoised" : "_noisy";
            this.screenshot(name + suffix);
            for (DebugView view : new DebugView[]{DebugView.DIFFUSE_GI, DebugView.SPECULAR_GI}) {
                this.configure(config -> config.debugView = view);
                this.screenshot(name + suffix + "_" + view.name().toLowerCase(Locale.ROOT));
            }
            this.configure(config -> config.debugView = DebugView.NONE);
        }
    }

    final void goTo(int time, String pose, int ticks) {
        this.run("time set " + time);
        this.run("tp @a " + pose);
        this.context.waitTicks(ticks);
    }

    /** Waits until all terrain around the new place is there, which takes much longer in some places than in others. */
    final void goToDimension(String dimension, String pose) {
        this.run("execute in minecraft:" + dimension + " run tp @a " + pose);
        this.context.waitTicks(ARRIVAL_TICKS);

        int sections = 0;
        int quietTicks = 0;
        for (int tick = 0; tick < MAX_LOADING_TICKS && quietTicks < QUIET_TICKS; tick++) {
            this.context.waitTick();
            int current = this.context.computeOnClient(
                    client -> SunflowerRenderer.instance().stats().blas().blasCount());
            quietTicks = current == sections ? quietTicks + 1 : 0;
            sections = current;
        }
    }

    final void screenshot(String name) {
        this.context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS));
    }
}
