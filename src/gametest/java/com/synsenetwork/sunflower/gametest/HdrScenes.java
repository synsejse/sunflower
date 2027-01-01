package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.hdr.HdrDisplay;
import com.synsenetwork.sunflower.client.render.warp.CameraTurn;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;

import java.awt.image.BufferedImage;

/**
 * What an HDR display gets. {@code RT_HDR=1 scripts/headless.sh} runs the game on one, as far as Vulkan can tell;
 * without it the settings change nothing but the debug view.
 */
final class HdrScenes extends SceneGroup {
    /** Enough for a knot of light, without turning a whole bank of gas white. */
    private static final double MIN_HIGHLIGHT_SHARE = 0.001;
    private static final double MAX_HIGHLIGHT_SHARE = 0.1;
    /** A knot above paper white still has at least one bright channel after the SDR curve and dithering. */
    private static final int SDR_HIGHLIGHT = 180;

    HdrScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** The picture, the frame warp and a debug view in HDR, and back in SDR without a restart. */
    void output() {
        this.configure(config -> config.hdr = true);
        this.settle();
        String output = this.context.computeOnClient(client -> {
            HdrDisplay display = SunflowerRenderer.instance().output.hdr.display;
            if (HAS_HDR_DISPLAY && !display.isHdr()) {
                throw new AssertionError("Expected HDR output, got " + display.status());
            }
            if (!display.isHdr() && display.whyNot() == null) {
                throw new AssertionError("Missing reason for SDR output after selecting HDR");
            }
            return display.status();
        });

        // The warp turns FP16 pictures, and a reload compares the pipelines that HDR compiled on first use.
        this.context.runOnClient(client -> SunflowerRenderer.instance().output.frameWarp
                .setTestTurn(CameraTurn.NONE, new CameraTurn(2, 1)));
        this.reloadShaders();
        this.context.runOnClient(client -> SunflowerRenderer.instance().output.frameWarp.clearTestTurn());

        // Glow covers the screen but leaves the world's HDR highlights visible through it and the HUD.
        this.run("gamemode creative @a");
        this.run("item replace entity @a weapon.mainhand with minecraft:torch");
        this.goTo(GOLDEN_HOUR - 600, "14.823 135 58.499 90 -8");
        this.screenshot("hdr_torch_backdrop");
        this.run("item replace entity @a weapon.mainhand with minecraft:air");
        this.run("gamemode spectator @a");

        // Keep the HUD out of the brightness measurements.
        this.toggleHud();
        this.configure(config -> config.debugView = DebugView.HDR_BRIGHTNESS);
        this.nightSky();
        this.goTo(GOLDEN_HOUR - 600, "14.823 135 58.499 90 -8");
        this.screenshot("hdr_brightness");
        this.toggleHud();

        // A view of a buffer goes to the display like a HUD.
        this.configure(config -> config.debugView = DebugView.ROUGHNESS);
        this.settle();
        this.configure(config -> config.debugView = DebugView.NONE);
        this.settle();
        this.context.runOnClient(client -> {
            String status = SunflowerRenderer.instance().output.hdr.display.status();
            if (!status.equals(output)) {
                throw new AssertionError("A debug view changed display output to " + status);
            }
        });

        this.configure(config -> config.hdr = false);
        this.settle();
        this.context.runOnClient(client -> {
            if (SunflowerRenderer.instance().output.hdr.display.isHdr()) {
                throw new AssertionError("Expected SDR after disabling HDR");
            }
        });

        // On an SDR display the view shows what an HDR one would get, here with the HUD.
        this.configure(config -> config.debugView = DebugView.HDR_BRIGHTNESS);
        this.screenshot("hdr_brightness_sdr_preview");
        this.configure(config -> config.debugView = DebugView.NONE);
    }

    /** Face away from the moon, so that only the gas and the stars can pass paper white. */
    private void nightSky() {
        // At the default night brightness even the brightest knots can fall below paper white.
        this.configure(config -> {
            config.clouds = false;
            config.nightBrightness = 1;
        });
        this.goTo(NIGHT + 2 * DAY_TICKS, "14.823 220 58.499 180 -55");
        this.checkNebula(this.picture("hdr_nebula"), this.starsAlone("hdr_nebula_stars"), null);

        // A thinner band lower in the sky, with the least headroom at the default peak brightness.
        this.configure(config -> config.paperWhite = HdrDisplay.MAX_PAPER_WHITE_NITS);
        this.goTo(20 * DAY_TICKS + 20372, "14.823 220 58.499 -45.54 -44.21");
        BufferedImage stars = this.starsAlone("hdr_nebula_late_stars");
        this.checkNebula(this.picture("hdr_nebula_late"), stars, null);

        // The same band must still reach HDR in the preview when the swapchain is SDR.
        this.configure(config -> config.hdr = false);
        BufferedImage preview = this.picture("hdr_nebula_late_sdr_preview");
        this.configure(config -> config.debugView = DebugView.NONE);
        BufferedImage sdr = this.picture("hdr_nebula_late_sdr");
        this.checkNebula(preview, stars, sdr);
        this.configure(config -> {
            config.hdr = true;
            config.debugView = DebugView.HDR_BRIGHTNESS;
            SunflowerConfig defaults = new SunflowerConfig();
            config.paperWhite = defaults.paperWhite;
            config.nightBrightness = defaults.nightBrightness;
            config.clouds = true;
        });
    }

    private BufferedImage starsAlone(String name) {
        this.configure(config -> config.nightNebulae = false);
        BufferedImage stars = this.picture(name);
        this.configure(config -> config.nightNebulae = true);
        return stars;
    }

    private void checkNebula(BufferedImage sky, BufferedImage stars, @Nullable BufferedImage sdr) {
        int brightInSdr = 0;
        int highlights = 0;
        for (int y = 0; y < sky.getHeight(); y++) {
            for (int x = 0; x < sky.getWidth(); x++) {
                if (!this.passesPaperWhite(sky.getRGB(x, y)) || this.passesPaperWhite(stars.getRGB(x, y))) {
                    continue;
                }

                highlights++;
                if (sdr != null) {
                    int shown = sdr.getRGB(x, y);
                    int peak = Math.max(ARGB.red(shown), Math.max(ARGB.green(shown), ARGB.blue(shown)));
                    if (peak >= SDR_HIGHLIGHT) {
                        brightInSdr++;
                    }
                }
            }
        }
        double share = (double) highlights / (sky.getWidth() * sky.getHeight());
        if (share < MIN_HIGHLIGHT_SHARE || share > MAX_HIGHLIGHT_SHARE) {
            throw new AssertionError("Nebula has " + highlights + " pixels above paper white");
        }
        // Allow for motion at the edges while switching views. A display-dependent sky loses entire knots.
        if (sdr != null && brightInSdr < highlights / 2) {
            throw new AssertionError("Only " + brightInSdr + " of " + highlights + " nebula highlights remain in SDR");
        }
    }

    /** HDR Brightness draws everything up to paper white in gray. */
    private boolean passesPaperWhite(int rgb) {
        return ARGB.red(rgb) != ARGB.green(rgb) || ARGB.green(rgb) != ARGB.blue(rgb);
    }
}
