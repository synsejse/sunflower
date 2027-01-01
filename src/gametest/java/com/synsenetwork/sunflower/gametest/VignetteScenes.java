package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;

/** The upper corner of the night sky, clear of the HUD, in vanilla's main target and on the HDR backdrop. */
final class VignetteScenes extends SceneGroup {
    /** Allow a couple of steps of the 8-bit picture for dithering and temporal noise. */
    private static final int TOLERANCE = 2;

    VignetteScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void corners() {
        // Keep the sky still and dark enough for vanilla's vignette to show up if it gets through.
        this.configure(config -> {
            config.clouds = false;
            config.eyeAdaptationStrength = 0;
            config.vignette = false;
        });
        this.goTo(NIGHT, "14.823 220 58.499 180 -55");
        this.checkCorner("sdr");

        this.configure(config -> config.hdr = true);
        this.settle();
        boolean hdr = this.context.computeOnClient(client -> SunflowerRenderer.instance().output.hdr.display.isHdr());
        if (HAS_HDR_DISPLAY && !hdr) {
            throw new AssertionError("Expected an HDR backdrop for the border warning");
        }
        if (hdr) {
            this.checkCorner("hdr");
        }

        this.configure(config -> {
            config.hdr = false;
            config.clouds = true;
            config.eyeAdaptationStrength = new SunflowerConfig().eyeAdaptationStrength;
            config.vignette = true;
        });
    }

    private void checkCorner(String output) {
        // Only Sunflower's switch should darken the corner.
        this.context.runOnClient(client -> client.options.vignette().set(false));
        VignetteScenes.Corner clear = this.corner(output + "_clear");
        this.context.runOnClient(client -> client.options.vignette().set(true));
        VignetteScenes.Corner vanilla = this.corner(output + "_vanilla");
        this.configure(config -> config.vignette = true);
        VignetteScenes.Corner shaded = this.corner(output + "_shaded");
        this.configure(config -> config.vignette = false);

        // Bring the warning to the player without moving the border. The red overlay takes away green and blue.
        int distance = this.context.computeOnClient(client -> client.level.getWorldBorder().getWarningBlocks());
        this.context.runOnClient(client -> client.level.getWorldBorder().setWarningBlocks(Integer.MAX_VALUE));
        VignetteScenes.Corner warning = this.corner(output + "_border");
        this.context.runOnClient(client -> client.level.getWorldBorder().setWarningBlocks(distance));

        if (Math.abs(clear.green - vanilla.green) > TOLERANCE || shaded.green >= clear.green - TOLERANCE) {
            throw new AssertionError(output + " vignette: clear " + clear + ", vanilla " + vanilla
                    + ", shaded " + shaded);
        }
        if (Math.abs(clear.red - warning.red) > TOLERANCE || warning.green >= clear.green - TOLERANCE) {
            throw new AssertionError(output + " border: clear " + clear + ", warning " + warning);
        }
    }

    private Corner corner(String name) {
        BufferedImage sky = this.picture("vignette_" + name);
        int width = sky.getWidth() / 8;
        int height = sky.getHeight() / 8;
        int red = 0;
        int green = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = sky.getRGB(x, y);
                red += ARGB.red(rgb);
                green += ARGB.green(rgb);
            }
        }
        return new Corner(red / (width * height), green / (width * height));
    }

    /** Mean red and green in the top left of the 8-bit screenshot. */
    private record Corner(int red, int green) {
    }
}
