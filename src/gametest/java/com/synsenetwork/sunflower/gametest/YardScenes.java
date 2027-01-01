package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.SunflowerConfigScreen;
import com.synsenetwork.sunflower.client.data.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** Everyday blocks, mobs and menus, standing still and moving. */
final class YardScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** A beacon looks for its pyramid every four seconds. */
    private static final int BEACON_TICKS = 80;
    /** Of 255, for the whole picture. */
    private static final double MIN_BANNER_SHADOW = 1.5;
    /** Of 255, the most any patch of shaded concrete may darken under the hidden player's feet. */
    private static final double MAX_FOOT_SHADOW = 20;

    YardScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** A tree, glass, water, plants and a lantern on flat ground, close up. */
    void yard() {
        this.run("gamemode creative @a");
        this.visit("0.5 -60 0.5");
        this.run("place feature minecraft:oak 4 -60 9");
        this.run("fill -3 -61 5 -1 -61 8 water");
        this.run("fill -5 -60 5 -5 -58 8 red_stained_glass");
        this.run("fill -1 -60 12 -1 -58 12 stone");
        this.run("setblock 1 -60 5 short_grass");
        this.run("setblock 2 -60 4 poppy");
        this.run("setblock 0 -60 8 oak_fence");
        this.run("setblock 0 -59 8 lantern");
        this.goTo(MORNING, "1.5 -60 0.5 0 12");
        this.screenshot("yard_morning");

        this.configure(config -> config.sunShadows = false);
        this.screenshot("yard_no_shadows");
        this.configure(config -> config.sunShadows = true);

        this.context.runOnClient(client -> client.gui.setScreen(new VideoSettingsScreen(null, client, client.options)));
        this.context.waitTicks(5);
        this.screenshot("video_settings");

        this.context.runOnClient(client -> client.gui.setScreen(SunflowerConfigScreen.create(null)));
        this.context.waitTicks(5);
        this.screenshot("sunflower_settings");
        this.context.getInput().setCursorPos(300, 400);
        this.context.getInput().scroll(-50);
        this.context.waitTicks(20);
        this.screenshot("sunflower_settings_debug");

        this.context.runOnClient(client -> client.gui.setScreen(null));
        this.context.waitTicks(5);

        this.goTo(NOON + 1500, "5.5 -60 4.5 10 45");
        this.screenshot("leaf_shadows");
        this.goTo(NIGHT, "1.5 -60 0.5 0 12");
        this.screenshot("yard_night");
    }

    /** A low sun casts the player's shadow. Under a roof, the hidden feet must leave no black imprint. */
    void underfoot() {
        this.visit("-30.5 -60 -4.5");
        this.run("fill -38 -61 -12 -24 -61 2 white_concrete");
        this.toggleHud();
        this.goTo(MORNING, "-30.5 -60 -4.5 90 83");
        this.screenshot("feet_day");

        this.run("fill -36 -57 -10 -26 -57 0 stone");
        BufferedImage shade = this.picture("feet_shade");
        this.configure(config -> config.restirPt = true);
        BufferedImage shared = this.picture("feet_shade_shared");
        this.configure(config -> config.restirPt = false);
        this.run("gamemode spectator @a");
        BufferedImage empty = this.picture("feet_absent");
        this.run("gamemode creative @a");
        this.toggleHud();

        double deepest = Math.max(this.difference(shade, empty, REFERENCE_BLOCK_PIXELS).largest(),
                this.difference(shared, empty, REFERENCE_BLOCK_PIXELS).largest());
        if (deepest > MAX_FOOT_SHADOW) {
            throw new AssertionError("Hidden feet change shaded ground by " + deepest + " of 255");
        }
    }

    /** Block entities, mobs, an item and the player's own shadow, next to the plain yard. */
    void dynamicYard() {
        this.visit("40.5 -60 0.5");
        this.run("setblock 38 -60 5 chest[facing=north]");
        this.run("setblock 40 -60 4 oak_sign[rotation=8]"
                + "{front_text:{messages:[\"Sunflower\",\"traced sign\",\"\",\"line four\"]}}");
        this.run("setblock 42 -60 5 red_bed[facing=south,part=foot]");
        this.run("setblock 42 -60 6 red_bed[facing=south,part=head]");
        this.run("setblock 36 -60 6 campfire");
        this.run("setblock 38 -60 3 decorated_pot");
        this.run("summon cow 44.5 -60 6.5 {NoAI:1b,Rotation:[140f,0f]}");
        this.run("summon villager 39.5 -60 7.5 {NoAI:1b,Rotation:[180f,0f],"
                + "VillagerData:{type:\"minecraft:plains\",profession:\"minecraft:leatherworker\",level:3}}");
        this.run("summon item 41.2 -60 3 {Item:{id:\"minecraft:diamond\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        this.goTo(MORNING, "40.5 -60 0.5 0 15");
        this.screenshot("yard_entities");
        this.goTo(MORNING, "39.8 -60 5.3 15 15");
        this.screenshot("villager_closeup");
        this.goTo(MORNING, "38.5 -60 1.4 0 38");
        this.screenshot("pot_closeup");
        this.goTo(NIGHT, "40.5 -60 0.5 0 15");
        this.screenshot("yard_entities_night");

        // The sun is in the east, so the player's shadow falls to the west, in front of these feet. So does that of
        // a villager behind the camera, which vanilla doesn't draw.
        this.run("summon villager 41.3 -60 -2.3 {NoAI:1b,Rotation:[90f,0f]}");
        this.goTo(MORNING, "40.5 -60 -3.5 90 45");
        BufferedImage shadows = this.picture("player_shadow");
        // Vanilla doesn't draw this banner either.
        this.run("setblock 41 -60 -5 white_banner[rotation=4]");
        double darker = this.difference(shadows, this.picture("banner_shadow"), REFERENCE_BLOCK_PIXELS).brighter();
        this.run("setblock 41 -60 -5 air");
        LOGGER.info("A banner behind the camera makes the ground {} of 255 darker", darker);
        if (darker < MIN_BANNER_SHADOW) {
            throw new AssertionError("The banner behind the camera casts no shadow, only " + darker + " of 255");
        }

        // One of each remaining kind of submission: flames, leash, outline, armour, banner, beam, block models.
        this.visit("70.5 -60 0.5");
        this.run("summon armor_stand 68.5 -60 5.5 {HasVisualFire:1b,Rotation:[180f,0f]}");
        this.run("summon armor_stand 70.5 -60 5.5 {Rotation:[180f,0f],equipment:{"
                + "head:{id:\"minecraft:diamond_helmet\"},chest:{id:\"minecraft:leather_chestplate\"},"
                + "legs:{id:\"minecraft:iron_leggings\",components:{\"minecraft:enchantment_glint_override\":true}}}}");
        this.run("setblock 73 -60 6 oak_fence");
        this.run("summon pig 75.5 -60 5.5 {NoAI:1b,Glowing:1b,Rotation:[160f,0f],leash:[I;73,-60,6]}");
        this.run("setblock 66 -60 6 magenta_banner[rotation=8]{patterns:["
                + "{pattern:\"minecraft:creeper\",color:\"black\"}]}");
        this.run("summon block_display 71.5 -60 3 {Glowing:1b,block_state:{id:\"minecraft:grass_block\"},"
                + "transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],scale:[0.5f,0.5f,0.5f],"
                + "right_rotation:[0f,0f,0f,1f]}}");
        this.run("summon falling_block 69.5 -58 3.5 {NoGravity:1b,Time:1,BlockState:{id:\"minecraft:sand\"}}");
        this.run("fill 75 -61 11 77 -61 13 iron_block");
        this.run("setblock 76 -60 12 beacon");
        this.goTo(MORNING, "70.5 -60 0.5 0 8");
        this.context.waitTicks(BEACON_TICKS);
        this.screenshot("yard_effects");

        // Cracks, which vanilla draws over the traced block.
        this.run("setblock 80 -59 3 birch_planks");
        this.run("gamemode survival @a");
        this.goTo(MORNING, "80.5 -60 0.5 0 12");
        this.settle();
        this.context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
        this.context.waitTicks(25);
        this.screenshotNow("block_cracks");
        this.context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
    }

    /** The debug views, most of them while the camera and a cow walk, the view turns and a diamond spins. */
    void motion() {
        this.run("gamemode creative @a");
        this.visit("100.5 -60 0.5");
        this.run("place feature minecraft:oak 104 -60 10");
        this.run("setblock 98 -60 5 chest[facing=north]");
        this.run("setblock 103 -60 5 bricks");
        this.run("setblock 97 -60 8 red_stained_glass");
        this.run("setblock 102 -60 4 poppy");
        this.run("summon cow 99.5 -60 6.5 {NoAI:1b,Tags:[\"walker\"],Rotation:[-90f,0f]}");
        this.run("summon villager 102.5 -60 7.5 {NoAI:1b,Rotation:[180f,0f]}");
        this.run("summon item 100.9 -60 3 {Item:{id:\"minecraft:diamond\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        this.toggleHud();

        this.motionShot(DebugView.NONE, "motion_color");
        this.motionShot(DebugView.ALBEDO, "motion_albedo");
        this.motionShot(DebugView.NORMALS, "motion_normals");
        this.motionShot(DebugView.VIEW_Z, "motion_viewz");
        this.motionShot(DebugView.SUN_SHADOW, "motion_sun_shadow");
        this.motionShot(DebugView.MOTION_VECTORS, "motion_mv");
        this.motionShot(DebugView.MOTION_REPROJECTION, "motion_reprojection");

        this.configure(config -> config.debugView = DebugView.NONE);
        this.toggleHud();
    }

    /** Takes a screenshot whose previous frame is most of a tick of movement and a turn of the head away. */
    private void motionShot(DebugView view, String name) {
        this.run("tp @e[tag=walker] 99.5 -60 6.5 -90 0");
        this.goTo(MORNING, "101.3 -60 0.5 0 15");
        this.configure(config -> config.debugView = view);
        this.settle();

        this.context.getInput().holdKey(options -> options.keyRight);
        for (int tick = 0; tick < 8; tick++) {
            this.run("execute as @e[tag=walker] at @s run tp @s ~0.1 ~ ~");
            this.context.waitTick();
        }

        // The last frame came late in its tick; at 0 delta ticks this one goes back to the tick's beginning.
        this.context.runOnClient(client -> client.player.turn(8, 4));
        this.context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS).withDeltaTicks(0));
        this.context.getInput().releaseKey(options -> options.keyRight);
    }
}
