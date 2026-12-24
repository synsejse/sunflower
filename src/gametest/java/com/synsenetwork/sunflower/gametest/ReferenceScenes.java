package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * The game's picture against that of the photo mode, which averages the light of many frames without a denoiser. The
 * denoiser and ReSTIR may spread light over a few pixels, but not make more or less of it.
 */
final class ReferenceScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Large enough to even out noise, reflections of leaves and edges, small enough for a shadow. */
    private static final int BLOCK_PIXELS = 20;
    /** Of 255, how far the blocks may be off on average, and the whole picture. */
    private static final double MAX_BLOCK_ERROR = 2;
    private static final double MAX_BRIGHTNESS_ERROR = 1;

    ReferenceScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void pictures() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        // Both have to follow light equally far.
        this.configure(config -> {
            config.lightBounces = SunflowerConfig.MAX_LIGHT_BOUNCES;
            config.eyeAdaptation = false;
        });

        this.visit("1650.5 -57 -4.5");
        this.buildHall();
        this.compare("lamps", NIGHT, "1650.5 -57 -4.5 0 12");
        this.run("fill 1649 -52 8 1652 -52 11 air");
        this.compare("sunbeam", NOON, "1650.5 -57 -4.5 0 12");
        this.buildGarden();
        this.compare("garden", MORNING, "1650.5 -58 19.5 0 10");

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.lightBounces = defaults.lightBounces;
            config.eyeAdaptation = defaults.eyeAdaptation;
        });
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    /** White walls between a red and a blue one, metal, and lamps in two colors behind pillars. */
    private void buildHall() {
        this.run("fill 1641 -61 -7 1659 -52 14 smooth_quartz hollow");
        this.run("fill 1641 -60 -6 1641 -53 13 red_concrete");
        this.run("fill 1659 -60 -6 1659 -53 13 blue_concrete");
        this.run("fill 1642 -61 -6 1658 -61 13 polished_andesite");
        this.run("fill 1646 -60 4 1646 -53 4 quartz_pillar");
        this.run("fill 1654 -60 4 1654 -53 4 quartz_pillar");
        this.run("fill 1649 -60 10 1652 -58 10 gold_block");
        this.run("setblock 1645 -60 6 soul_lantern");
        this.run("setblock 1655 -60 6 lantern");
        this.run("setblock 1651 -60 5 redstone_torch");
    }

    private void buildGarden() {
        this.run("fill 1641 -61 22 1648 -61 29 water");
        this.run("fill 1650 -60 26 1653 -57 26 white_stained_glass");
        this.run("fill 1655 -60 26 1658 -57 29 oak_leaves[persistent=true]");
        this.run("fill 1640 -60 34 1660 -54 34 bricks");
        this.run("fill 1650 -60 23 1656 -60 24 short_grass");
        this.run("setblock 1649 -60 25 lantern");
    }

    private void compare(String name, int time, String pose) {
        this.goTo(time, pose);
        BufferedImage game = this.picture("reference_" + name + "_game");

        this.check(name, game, this.longExposure("reference_" + name));
    }

    private void check(String name, BufferedImage game, BufferedImage reference) {
        Difference difference = this.difference(game, reference, BLOCK_PIXELS);
        String result = String.format(Locale.ROOT,
                "%s: the game's picture is %.2f of 255 brighter than the reference, and blocks are %.2f off",
                name, difference.brighter(), difference.absolute());
        LOGGER.info(result);
        if (Math.abs(difference.brighter()) > MAX_BRIGHTNESS_ERROR || difference.absolute() > MAX_BLOCK_ERROR) {
            throw new AssertionError(result);
        }
    }
}
