package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.hdr.HdrDisplay;
import com.synsenetwork.sunflower.client.render.warp.CameraTurn;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What an HDR display gets. {@code RT_HDR=1 scripts/headless.sh} runs the game on one, as far as Vulkan can tell;
 * without it the settings change nothing but the debug view.
 */
final class HdrScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Enough for a knot of light, without turning a whole bank of gas white. */
    private static final double MIN_HIGHLIGHT_SHARE = 0.001;
    private static final double MAX_HIGHLIGHT_SHARE = 0.1;
    /** {@code -Psunflower.hdrGenerator}. FSR 3.1 runs on any GPU. */
    private static final FrameGeneratorKind GENERATOR =
            FrameGeneratorKind.valueOf(System.getProperty("sunflower.hdrGenerator"));

    HdrScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** The picture, the frame warp, a debug view and generated frames in HDR, and back in SDR without a restart. */
    void output() {
        this.configure(config -> config.hdr = true);
        String output = this.context.computeOnClient(client -> SunflowerRenderer.instance().hdr().display.status());
        if (HAS_HDR_DISPLAY && output.startsWith("SDR")) {
            throw new AssertionError("Expected HDR output, got " + output);
        }

        // The warp turns FP16 pictures, and a reload compares the pipelines that HDR compiled on first use.
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp()
                .setTestTurn(CameraTurn.NONE, new CameraTurn(2, 1)));
        this.reloadShaders();
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp().clearTestTurn());

        // Keep the HUD out of the brightness measurements.
        this.toggleHud();
        this.configure(config -> config.debugView = DebugView.HDR_BRIGHTNESS);
        this.nightSky();
        this.goTo(GOLDEN_HOUR - 600, "14.823 135 58.499 90 -8", 30);
        this.screenshot("hdr_brightness");
        this.toggleHud();

        // A view of a buffer goes to the display like a HUD.
        this.configure(config -> config.debugView = DebugView.ROUGHNESS);
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            if (GENERATOR == FrameGeneratorKind.FSR_4) {
                config.upscaler = UpscalerKind.FSR_4;
                config.upscaling = UpscalingMode.PERFORMANCE;
            }
            config.frameGenerator = GENERATOR;
            config.frameGeneration = true;
        });
        this.context.waitTicks(35);
        this.context.runOnClient(client -> {
            var renderer = SunflowerRenderer.instance();
            String status = renderer.hdr().display.status();
            if (!status.equals(output)) {
                throw new AssertionError("Frame generation changed output to " + status);
            }
            if (GENERATOR == FrameGeneratorKind.FSR_4 && renderer.currentFrame().upscaler() != UpscalerKind.FSR_4) {
                throw new AssertionError("FSR 4 upscaling failed");
            }

            var stats = renderer.framePresenter().stats();
            LOGGER.info("{} on {} {}", GENERATOR, output, stats);
            if (renderer.currentFrame().generator() != GENERATOR || stats.shownPerSecond() <= 0) {
                throw new AssertionError("No " + GENERATOR + " presents on " + output + " " + stats);
            }
        });

        this.configure(config -> config.hdr = false);
        this.context.runOnClient(client -> {
            var renderer = SunflowerRenderer.instance();
            if (renderer.hdr().display.isHdr() || renderer.currentFrame().generator() != GENERATOR) {
                throw new AssertionError("Expected SDR frame generation after disabling HDR");
            }
        });

        this.configure(config -> {
            var defaults = new SunflowerConfig();
            config.frameGeneration = false;
            config.frameGenerator = defaults.frameGenerator;
            config.upscaler = defaults.upscaler;
            config.upscaling = defaults.upscaling;
        });
        // On an SDR display the view shows what an HDR one would get, here with the HUD.
        this.configure(config -> config.debugView = DebugView.HDR_BRIGHTNESS);
        this.screenshot("hdr_brightness_sdr_preview");
        this.configure(config -> config.debugView = DebugView.NONE);
    }

    /** Face away from the moon and take the stars out so only the gas can pass paper white. */
    private void nightSky() {
        this.configure(config -> {
            config.clouds = false;
            config.stars = false;
        });
        this.goTo(NIGHT + 2 * DAY_TICKS, "14.823 220 58.499 180 -55", 30);
        this.checkNebula("hdr_nebula");

        // A thinner band lower in the sky, with the least headroom at the default peak brightness.
        this.configure(config -> config.paperWhite = HdrDisplay.MAX_PAPER_WHITE_NITS);
        this.goTo(20 * DAY_TICKS + 20372, "14.823 220 58.499 -45.54 -44.21", 30);
        this.checkNebula("hdr_nebula_late");
        this.configure(config -> {
            config.paperWhite = new SunflowerConfig().paperWhite;
            config.clouds = true;
            config.stars = true;
        });
    }

    private void checkNebula(String name) {
        // HDR Brightness draws everything up to paper white in gray.
        var sky = this.picture(name);
        int highlights = 0;
        for (int y = 0; y < sky.getHeight(); y++) {
            for (int x = 0; x < sky.getWidth(); x++) {
                int rgb = sky.getRGB(x, y);
                if (ARGB.red(rgb) != ARGB.green(rgb) || ARGB.green(rgb) != ARGB.blue(rgb)) {
                    highlights++;
                }
            }
        }
        double share = (double) highlights / (sky.getWidth() * sky.getHeight());
        if (share < MIN_HIGHLIGHT_SHARE || share > MAX_HIGHLIGHT_SHARE) {
            throw new AssertionError(name + " has " + highlights + " pixels above paper white");
        }
    }
}
