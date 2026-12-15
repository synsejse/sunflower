package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.SunflowerConfigScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;

import java.nio.file.Path;

/** Renders temporary worlds and saves screenshots to look at. Run it with -Psunflower.validation. */
public class SunflowerGameTest implements FabricClientGameTest {
    private static final Path SCREENSHOTS = Path.of(System.getProperty("sunflower.screenshotDir"));
    /** A river through woods and hills near spawn. */
    private static final String SEED = "-310887133661375858";

    private static final int MORNING = 1950;
    private static final int NOON = 6000;
    private static final int SUNSET = 12700;
    private static final int NIGHT = 18000;

    @Override
    public void runTest(ClientGameTestContext context) {
        // Consistent settings would cap the render distance.
        try (var world = context.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(settings -> settings.setSeed(SEED)).create()) {
            context.runOnClient(client -> {
                client.options.renderDistance().set(12);
                client.options.broadcastOptions();
            });
            world.getServer().runCommand("gamerule advance_time false");
            world.getServer().runCommand("gamerule spawn_mobs false");
            world.getServer().runCommand("weather clear 1000000");
            world.getServer().runCommand("gamemode creative @a");
            world.getServer().runCommand("item replace entity @a weapon.mainhand with minecraft:oak_sapling");
            this.landscape(context, world);
        }

        // A second world right after: the first one's scene must be gone.
        try (var world = context.worldBuilder().create()) {
            context.waitTicks(100);
            this.screenshot(context, "second_world");
            this.yard(context, world);
            this.dynamicYard(context, world);
            this.motion(context, world);
        }
    }

    /** A tree, glass, water, plants and a lantern on flat ground, close up. */
    private void yard(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 0.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("place feature minecraft:oak 4 -60 9");
        server.runCommand("fill -3 -61 5 -1 -61 8 water");
        server.runCommand("fill -5 -60 5 -5 -58 8 red_stained_glass");
        server.runCommand("fill -1 -60 12 -1 -58 12 stone");
        server.runCommand("setblock 1 -60 5 short_grass");
        server.runCommand("setblock 2 -60 4 poppy");
        server.runCommand("setblock 0 -60 8 oak_fence");
        server.runCommand("setblock 0 -59 8 lantern");
        this.goTo(context, world, MORNING, "1.5 -60 0.5 0 12", 40);
        this.screenshot(context, "yard_morning");

        context.runOnClient(client -> SunflowerConfig.HANDLER.instance().sunShadows = false);
        context.waitTicks(5);
        this.screenshot(context, "yard_no_shadows");
        context.runOnClient(client -> SunflowerConfig.HANDLER.instance().sunShadows = true);
        context.waitTicks(5);

        context.runOnClient(client -> client.gui.setScreen(new VideoSettingsScreen(null, client, client.options)));
        context.waitTicks(5);
        this.screenshot(context, "video_settings");

        context.runOnClient(client -> client.gui.setScreen(SunflowerConfigScreen.create(null)));
        context.waitTicks(5);
        this.screenshot(context, "sunflower_settings");
        context.getInput().setCursorPos(300, 400);
        context.getInput().scroll(-50);
        context.waitTicks(20);
        this.screenshot(context, "sunflower_settings_debug");

        context.runOnClient(client -> client.gui.setScreen(null));
        context.waitTicks(5);

        this.goTo(context, world, NOON + 1500, "5.5 -60 4.5 10 45", 40);
        this.screenshot(context, "leaf_shadows");
        this.goTo(context, world, NIGHT, "1.5 -60 0.5 0 12", 40);
        this.screenshot(context, "yard_night");
    }

    /** Block entities, mobs, an item and the player's own shadow, next to the plain yard. */
    private void dynamicYard(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("tp @a 40.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("setblock 38 -60 5 chest[facing=north]");
        server.runCommand("setblock 40 -60 4 oak_sign[rotation=8]"
                + "{front_text:{messages:[\"Sunflower\",\"traced sign\",\"\",\"line four\"]}}");
        server.runCommand("setblock 42 -60 5 red_bed[facing=south,part=foot]");
        server.runCommand("setblock 42 -60 6 red_bed[facing=south,part=head]");
        server.runCommand("setblock 36 -60 6 campfire");
        server.runCommand("setblock 38 -60 3 decorated_pot");
        server.runCommand("summon cow 44.5 -60 6.5 {NoAI:1b,Rotation:[140f,0f]}");
        server.runCommand("summon villager 39.5 -60 7.5 {NoAI:1b,Rotation:[180f,0f],"
                + "VillagerData:{type:\"minecraft:plains\",profession:\"minecraft:leatherworker\",level:3}}");
        server.runCommand("summon item 41.2 -60 3 {Item:{id:\"minecraft:diamond\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        this.goTo(context, world, MORNING, "40.5 -60 0.5 0 15", 60);
        this.screenshot(context, "yard_entities");
        this.goTo(context, world, MORNING, "39.8 -60 5.3 15 15", 10);
        this.screenshot(context, "villager_closeup");
        this.goTo(context, world, MORNING, "38.5 -60 1.4 0 38", 10);
        this.screenshot(context, "pot_closeup");
        this.goTo(context, world, NIGHT, "40.5 -60 0.5 0 15", 20);
        this.screenshot(context, "yard_entities_night");

        // The sun is in the east, so the player's shadow falls to the west, in front of these feet. So does that of
        // a villager behind the camera, which vanilla doesn't draw.
        server.runCommand("summon villager 41.3 -60 -2.3 {NoAI:1b,Rotation:[90f,0f]}");
        this.goTo(context, world, MORNING, "40.5 -60 -3.5 90 45", 40);
        this.screenshot(context, "player_shadow");

        // One of each remaining kind of submission: flames, leash, outline, armour, banner, beam, block models.
        server.runCommand("tp @a 70.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("summon armor_stand 68.5 -60 5.5 {HasVisualFire:1b,Rotation:[180f,0f]}");
        server.runCommand("summon armor_stand 70.5 -60 5.5 {Rotation:[180f,0f],equipment:{"
                + "head:{id:\"minecraft:diamond_helmet\"},chest:{id:\"minecraft:leather_chestplate\"},"
                + "legs:{id:\"minecraft:iron_leggings\",components:{\"minecraft:enchantment_glint_override\":true}}}}");
        server.runCommand("setblock 73 -60 6 oak_fence");
        server.runCommand("summon pig 75.5 -60 5.5 {NoAI:1b,Glowing:1b,Rotation:[160f,0f],leash:[I;73,-60,6]}");
        server.runCommand("setblock 66 -60 6 magenta_banner[rotation=8]{patterns:["
                + "{pattern:\"minecraft:creeper\",color:\"black\"}]}");
        server.runCommand("summon block_display 71.5 -60 3 {Glowing:1b,block_state:{id:\"minecraft:grass_block\"},"
                + "transformation:{translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],scale:[0.5f,0.5f,0.5f],"
                + "right_rotation:[0f,0f,0f,1f]}}");
        server.runCommand("summon falling_block 69.5 -58 3.5 {NoGravity:1b,Time:1,BlockState:{id:\"minecraft:sand\"}}");
        server.runCommand("fill 75 -61 11 77 -61 13 iron_block");
        server.runCommand("setblock 76 -60 12 beacon");
        this.goTo(context, world, MORNING, "70.5 -60 0.5 0 8", 100);
        this.screenshot(context, "yard_effects");

        // Cracks, which vanilla draws over the traced block.
        server.runCommand("setblock 80 -59 3 birch_planks");
        server.runCommand("gamemode survival @a");
        this.goTo(context, world, MORNING, "80.5 -60 0.5 0 12", 40);
        context.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
        context.waitTicks(25);
        this.screenshot(context, "block_cracks");
        context.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT);
    }

    /** The debug views, most of them while the camera and a cow walk, the view turns and a diamond spins. */
    private void motion(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 100.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("place feature minecraft:oak 104 -60 10");
        server.runCommand("setblock 98 -60 5 chest[facing=north]");
        server.runCommand("setblock 103 -60 5 bricks");
        server.runCommand("setblock 97 -60 8 red_stained_glass");
        server.runCommand("setblock 102 -60 4 poppy");
        server.runCommand("summon cow 99.5 -60 6.5 {NoAI:1b,Tags:[\"walker\"],Rotation:[-90f,0f]}");
        server.runCommand("summon villager 102.5 -60 7.5 {NoAI:1b,Rotation:[180f,0f]}");
        server.runCommand("summon item 100.9 -60 3 {Item:{id:\"minecraft:diamond\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        context.runOnClient(client -> client.gui.hud.toggle());

        this.motionShot(context, world, DebugView.NONE, "motion_color");
        this.motionShot(context, world, DebugView.ALBEDO, "debug_albedo");
        this.motionShot(context, world, DebugView.NORMALS, "debug_normals");
        this.motionShot(context, world, DebugView.VIEW_Z, "debug_viewz");
        this.motionShot(context, world, DebugView.SUN_SHADOW, "debug_sun_shadow");
        this.motionShot(context, world, DebugView.MOTION_VECTORS, "debug_mv");
        this.motionShot(context, world, DebugView.MOTION_REPROJECTION, "debug_reprojection");

        context.runOnClient(client -> {
            SunflowerConfig.HANDLER.instance().debugView = DebugView.NONE;
            client.gui.hud.toggle();
        });
        context.waitTicks(5);
    }

    /** Takes a screenshot whose previous frame is most of a tick of movement and a turn of the head away. */
    private void motionShot(ClientGameTestContext context, TestSingleplayerContext world, DebugView view,
                            String name) {
        world.getServer().runCommand("tp @e[tag=walker] 99.5 -60 6.5 -90 0");
        this.goTo(context, world, MORNING, "101.3 -60 0.5 0 15", 20);
        context.runOnClient(client -> SunflowerConfig.HANDLER.instance().debugView = view);

        context.getInput().holdKey(options -> options.keyRight);
        for (int tick = 0; tick < 8; tick++) {
            world.getServer().runCommand("execute as @e[tag=walker] at @s run tp @s ~0.1 ~ ~");
            context.waitTick();
        }

        // The last frame came late in its tick; at 0 delta ticks this one goes back to the tick's beginning.
        context.runOnClient(client -> client.player.turn(8, 4));
        context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS).withDeltaTicks(0));
        context.getInput().releaseKey(options -> options.keyRight);
    }

    private void landscape(ClientGameTestContext context, TestSingleplayerContext world) {
        this.goTo(context, world, MORNING, "14.823 64 58.499 -72.3 4.2", 400);
        this.screenshot(context, "river_morning");

        context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        context.waitTicks(10);
        this.screenshot(context, "f3_debug");
        context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));
        context.waitTicks(2);

        this.goTo(context, world, MORNING, "14.823 64 58.499 -72.3 35", 20);
        this.screenshot(context, "outline");

        context.getInput().pressKey(InputConstants.KEY_F7);
        context.waitTicks(100);
        this.screenshot(context, "outline_vanilla");
        context.getInput().pressKey(InputConstants.KEY_F7);
        context.waitTicks(100);
        context.getInput().pressKey(InputConstants.KEY_F10);
        context.waitTicks(5);
        this.screenshot(context, "outline_toggled_back");

        world.getServer().runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());
        this.goTo(context, world, MORNING, "14.823 87 58.499 -72.3 23", 60);
        this.screenshot(context, "forest_morning");
        this.goTo(context, world, NOON, "14.823 87 58.499 -72.3 23", 20);
        this.screenshot(context, "forest_noon");
        this.goTo(context, world, SUNSET, "14.823 110 58.499 90 5", 40);
        this.screenshot(context, "sunset");
        this.goTo(context, world, NIGHT, "14.823 87 58.499 -72.3 23", 20);
        this.screenshot(context, "forest_night");

        // Another size, which needs new images.
        this.goTo(context, world, MORNING, "14.823 87 58.499 -72.3 23", 20);
        context.takeScreenshot(TestScreenshotOptions.of("forest_resized").withDestinationDir(SCREENSHOTS)
                .withSize(1600, 900));
        context.runOnClient(client -> client.gui.hud.toggle());
    }

    private void goTo(ClientGameTestContext context, TestSingleplayerContext world, int time, String pose, int ticks) {
        world.getServer().runCommand("time set " + time);
        world.getServer().runCommand("tp @a " + pose);
        context.waitTicks(ticks);
    }

    private void screenshot(ClientGameTestContext context, String name) {
        context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS));
    }
}
