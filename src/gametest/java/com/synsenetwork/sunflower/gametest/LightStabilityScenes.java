package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** Light that must stay still while nothing but the wind moves. */
final class LightStabilityScenes extends SceneGroup {
    private static final int PICTURES = 16;
    /** Light has its longest history after a second. */
    private static final int HISTORY_TICKS = 20;
    /** A little over one step of an 8-bit channel, allowing for dithering. */
    private static final double MAX_MEAN_CHANGE = 1.25;
    /** Of 255, how far the average color of leaves may be off from one picture to the next. */
    private static final double MAX_LEAF_CHANGE = 3;

    /** Parts of the finished picture in percent, clear of the HUD, the open window and its reflection. */
    private record Patch(String name, int left, int top, int right, int bottom) {
    }

    private static final Patch GLASS = new Patch("glass", 60, 28, 74, 40);
    private static final Patch FOAM = new Patch("water's edge", 73, 65, 80, 68);
    private static final Patch HELD = new Patch("held wool", 74, 92, 81, 97);
    private static final Patch LEAVES = new Patch("leaves", 40, 40, 60, 60);

    LightStabilityScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /**
     * Narrow skylights over a pool, two panes of glass and the player's hands. Only a few directions from the camera
     * reach the sky.
     */
    void underSkylights() {
        this.run("gamemode creative @a");
        this.visit("1300.5 -60 0.5 0 18");
        this.run("time set " + NOON);
        this.run("fill 1292 -63 -7 1308 -53 13 gray_concrete hollow");
        this.run("fill 1293 -62 -6 1307 -61 12 gray_concrete");
        this.run("fill 1298 -61 3 1302 -61 6 water");
        this.run("fill 1299 -53 4 1299 -53 6 air");
        this.run("setblock 1302 -53 -2 air");
        this.run("fill 1296 -60 7 1298 -56 7 white_stained_glass");
        this.run("fill 1296 -60 8 1298 -56 8 glass");
        this.run("fill 1302 -60 7 1304 -56 7 oak_leaves[persistent=true]");
        this.run("fill 1296 -58 13 1304 -57 13 air");
        this.run("item replace entity @a weapon.mainhand with white_wool");
        this.settle();

        // Hold the waves, wind and time of day still. The renderer keeps sampling the same light.
        this.run("tick freeze");
        try {
            this.settle();
            this.context.waitTicks(HISTORY_TICKS);
            this.checkLight("skylights", GLASS, FOAM, HELD);
        } finally {
            this.run("tick unfreeze");
            this.run("item replace entity @a weapon.mainhand with air");
        }
    }

    /** The player's hand in a closed room, with a dozen lamps around it. */
    void amongLamps() {
        this.run("gamemode creative @a");
        this.visit("1340.5 -60 0.5 0 10");
        this.run("time set " + NOON);
        this.run("fill 1332 -61 -8 1348 -55 8 gray_concrete hollow");
        for (int x = 1334; x <= 1346; x += 4) {
            for (int z = -5; z <= 5; z += 5) {
                this.run("setblock %d -56 %d lantern[hanging=true]".formatted(x, z));
            }
        }
        this.run("item replace entity @a weapon.mainhand with white_wool");
        this.settle();

        this.run("tick freeze");
        try {
            this.settle();
            this.context.waitTicks(HISTORY_TICKS);
            this.checkLight("lamps", HELD);
        } finally {
            this.run("tick unfreeze");
            this.run("item replace entity @a weapon.mainhand with air");
        }
    }

    /** The western sides of leaf blocks, which sunlight grazes at noon. Wind may move them, but not their shadows. */
    void leavesAtNoon() {
        this.run("gamemode creative @a");
        this.visit("1380.5 -60 0.5 -90 -10");
        this.run("fill 1385 -60 -4 1388 -56 4 cherry_leaves[persistent=true]");
        this.run("gamerule advance_time false");
        try {
            this.run("time set " + NOON);
            this.settle();
            this.context.waitTicks(HISTORY_TICKS);
            this.checkLeaves();
        } finally {
            this.run("gamerule advance_time true");
        }
    }

    private void checkLeaves() {
        double previous = this.brightness(LEAVES, this.picture("leaves_noon_0"));
        for (int i = 1; i < PICTURES; i++) {
            this.context.waitTicks(4);
            double brightness = this.brightness(LEAVES, this.picture("leaves_noon_" + i));
            if (Math.abs(brightness - previous) > MAX_LEAF_CHANGE) {
                throw new AssertionError(String.format(Locale.ROOT, "Leaves at noon flash from %.1f to %.1f", previous,
                        brightness));
            }
            previous = brightness;
        }
    }

    /** Average over the sequence so a single unusual frame cannot fail the check. */
    private void checkLight(String name, Patch... patches) {
        double[] changes = new double[patches.length];
        BufferedImage previous = this.picture(name + "_0");
        for (int i = 1; i < PICTURES; i++) {
            this.context.waitTicks(2);
            BufferedImage picture = this.picture(name + "_" + i);
            for (int j = 0; j < patches.length; j++) {
                changes[j] += this.meanChange(patches[j], previous, picture);
            }
            previous = picture;
        }

        for (int i = 0; i < patches.length; i++) {
            double change = changes[i] / (PICTURES - 1);
            if (change > MAX_MEAN_CHANGE) {
                throw new AssertionError(String.format(Locale.ROOT, "%s flickers by %.2f steps per channel",
                        patches[i].name(), change));
            }
        }
    }

    private double meanChange(Patch patch, BufferedImage before, BufferedImage picture) {
        int left = picture.getWidth() * patch.left() / 100;
        int right = picture.getWidth() * patch.right() / 100;
        int top = picture.getHeight() * patch.top() / 100;
        int bottom = picture.getHeight() * patch.bottom() / 100;
        long change = 0;
        long light = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int a = before.getRGB(x, y);
                int b = picture.getRGB(x, y);
                change += Math.abs(ARGB.red(a) - ARGB.red(b)) + Math.abs(ARGB.green(a) - ARGB.green(b))
                        + Math.abs(ARGB.blue(a) - ARGB.blue(b));
                light += ARGB.red(b) + ARGB.green(b) + ARGB.blue(b);
            }
        }
        if (light == 0) {
            throw new AssertionError("No light on " + patch.name());
        }
        return (double) change / (3 * (right - left) * (bottom - top));
    }

    private double brightness(Patch patch, BufferedImage picture) {
        long light = 0;
        int pixels = 0;
        for (int y = picture.getHeight() * patch.top() / 100; y < picture.getHeight() * patch.bottom() / 100; y++) {
            for (int x = picture.getWidth() * patch.left() / 100; x < picture.getWidth() * patch.right() / 100; x++) {
                int color = picture.getRGB(x, y);
                light += ARGB.red(color) + ARGB.green(color) + ARGB.blue(color);
                pixels++;
            }
        }
        return light / (3.0 * pixels);
    }
}
