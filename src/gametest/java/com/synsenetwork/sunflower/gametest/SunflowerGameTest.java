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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Renders temporary worlds and saves screenshots to look at. Run it with -Psunflower.validation, or without that and
 * with -Psunflower.benchmark to only measure GPU times in the log.
 */
public class SunflowerGameTest implements FabricClientGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final Path SCREENSHOTS = Path.of(System.getProperty("sunflower.screenshotDir"));
    private static final boolean BENCHMARK = Boolean.getBoolean("sunflower.benchmark");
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
            if (BENCHMARK) {
                this.benchmark(context, world);
                return;
            }
            this.landscape(context, world);
        }

        // A second world right after: the first one's scene must be gone.
        try (var world = context.worldBuilder().create()) {
            context.waitTicks(100);
            this.screenshot(context, "second_world");
            this.yard(context, world);
            this.dynamicYard(context, world);
            this.motion(context, world);
            this.coloredLights(context, world);
            this.lightMotion(context, world);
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

    /** A windowless hall with one of each kind of light, pillars and mobs that shade them, and every setting for it. */
    private void coloredLights(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 200.5 -60 -6.5");
        context.waitTicks(20);
        server.runCommand("fill 189 -61 -9 212 -54 16 stone_bricks hollow");
        server.runCommand("fill 190 -61 -8 211 -61 15 smooth_stone");
        server.runCommand("fill 189 -60 -8 189 -55 15 red_concrete");
        server.runCommand("fill 212 -60 -8 212 -55 15 lime_concrete");
        server.runCommand("fill 197 -60 3 197 -55 3 quartz_pillar");
        server.runCommand("fill 204 -60 3 204 -55 3 quartz_pillar");
        server.runCommand("setblock 194 -60 5 torch");
        server.runCommand("setblock 190 -58 9 wall_torch[facing=east]");
        server.runCommand("setblock 199 -60 9 soul_lantern");
        server.runCommand("setblock 207 -55 2 lantern[hanging=true]");
        server.runCommand("setblock 208 -60 8 sea_lantern");
        server.runCommand("setblock 202 -60 1 redstone_torch");
        server.runCommand("fill 201 -61 11 206 -61 13 lava");
        server.runCommand("setblock 193 -60 12 glowstone");
        server.runCommand("setblock 197 -60 13 respawn_anchor[charges=4]");
        server.runCommand("setblock 210 -60 12 copper_torch");
        server.runCommand("setblock 201 -60 5 oak_fence");
        server.runCommand("setblock 195 -60 2 red_stained_glass");
        server.runCommand("setblock 206 -60 5 oak_leaves[persistent=true]");
        server.runCommand("summon cow 199.5 -60 6.5 {NoAI:1b,Rotation:[140f,0f]}");
        server.runCommand("summon villager 203.5 -60 8.5 {NoAI:1b,Rotation:[180f,0f]}");
        context.runOnClient(client -> client.gui.hud.toggle());
        this.goTo(context, world, NOON, "200.5 -59 -6.5 0 12", 80);
        this.screenshot(context, "lights");

        this.configure(context, config -> config.emissiveLights = false);
        this.screenshot(context, "lights_vanilla_levels");
        this.configure(context, config -> config.emissiveLights = true);
        this.configure(context, config -> config.diffuseGi = false);
        this.screenshot(context, "lights_direct_only");
        this.configure(context, config -> config.specularReflections = false);
        this.screenshot(context, "lights_direct_diffuse_only");
        this.configure(context, config -> config.emissiveLights = false);
        this.screenshot(context, "lights_nothing_traced");
        this.configure(context, config -> {
            config.emissiveLights = true;
            config.diffuseGi = true;
            config.specularReflections = true;
        });
        context.getInput().pressKey(InputConstants.KEY_F10);
        context.waitTicks(20);
        this.screenshot(context, "lights_reloaded");

        for (DebugView view : new DebugView[]{DebugView.RESTIR_DI, DebugView.DIFFUSE_GI, DebugView.SPECULAR_GI}) {
            this.configure(context, config -> config.debugView = view);
            this.screenshot(context, "lights_debug_" + view.name().toLowerCase(Locale.ROOT));
        }
        this.configure(context, config -> config.debugView = DebugView.NONE);

        this.configure(context, config -> config.defaultRoughness = 0.15f);
        this.screenshot(context, "lights_glossy");
        this.configure(context, config -> config.debugView = DebugView.SPECULAR_GI);
        this.screenshot(context, "lights_glossy_specular");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.defaultRoughness = new SunflowerConfig().defaultRoughness;
        });

        this.goTo(context, world, NOON, "194.5 -59 1.5 0 30", 30);
        this.screenshot(context, "lights_torch_closeup");
        this.goTo(context, world, NOON, "203.5 -59 6.5 0 25", 30);
        this.screenshot(context, "lights_lava_closeup");

        context.runOnClient(client -> client.gui.hud.toggle());
        context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        this.goTo(context, world, NOON, "200.5 -59 -6.5 0 12", 30);
        this.screenshot(context, "lights_f3");
        context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));
    }

    /** The same hall with everything moving, then broken lights, a light in the hand, and the open night. */
    private void lightMotion(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("tag @e[type=cow,x=199,y=-60,z=6,distance=..3] add hall_walker");
        this.goTo(context, world, NOON, "198.5 -59 -5.5 0 12", 30);
        context.getInput().holdKey(options -> options.keyLeft);
        for (int tick = 0; tick < 12; tick++) {
            server.runCommand("execute as @e[tag=hall_walker] at @s run tp @s ~0.15 ~ ~");
            context.waitTick();
        }
        context.runOnClient(client -> client.player.turn(20, 4));
        this.screenshot(context, "lights_moving");
        context.getInput().releaseKey(options -> options.keyLeft);

        // Their sections change to the same mesh or none at all.
        server.runCommand("setblock 194 -60 5 air");
        server.runCommand("setblock 199 -60 9 air");
        server.runCommand("setblock 207 -55 2 air");
        server.runCommand("setblock 208 -60 8 air");
        server.runCommand("setblock 202 -60 1 air");
        server.runCommand("setblock 190 -58 9 air");
        server.runCommand("setblock 193 -60 12 air");
        server.runCommand("setblock 197 -60 13 air");
        server.runCommand("setblock 210 -60 12 air");
        server.runCommand("fill 201 -61 11 206 -61 13 smooth_stone");
        this.goTo(context, world, NOON, "200.5 -59 -2.5 0 12", 40);
        this.screenshot(context, "lights_broken");
        server.runCommand("item replace entity @a weapon.mainhand with minecraft:torch");
        context.waitTicks(20);
        this.screenshot(context, "lights_held_torch");
        server.runCommand("item replace entity @a weapon.mainhand with minecraft:soul_lantern");
        context.waitTicks(20);
        this.screenshot(context, "lights_held_soul_lantern");
        server.runCommand("item replace entity @a weapon.mainhand with air");

        server.runCommand("tp @a 240.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("fill 236 -60 8 245 -57 8 oak_planks");
        server.runCommand("fill 236 -56 4 245 -56 8 oak_slab");
        server.runCommand("setblock 240 -60 5 campfire");
        server.runCommand("setblock 237 -57 7 lantern[hanging=true]");
        server.runCommand("setblock 244 -57 7 soul_lantern[hanging=true]");
        server.runCommand("place feature minecraft:oak 248 -60 4");
        server.runCommand("summon villager 242.5 -60 4.5 {NoAI:1b,Rotation:[150f,0f]}");
        this.goTo(context, world, NIGHT, "240.5 -59 -2.5 0 8", 60);
        this.screenshot(context, "lights_night_camp");
        this.goTo(context, world, MORNING, "240.5 -59 -2.5 0 8", 60);
        this.screenshot(context, "lights_morning_camp");
        this.configure(context, config -> config.defaultRoughness = 0.15f);
        this.screenshot(context, "lights_morning_camp_glossy");
        this.configure(context, config -> config.defaultRoughness = new SunflowerConfig().defaultRoughness);
    }

    /** Looks over the forest with everything on, then without each part. The log has the times, see GpuProfiler. */
    private void benchmark(ClientGameTestContext context, TestSingleplayerContext world) {
        world.getServer().runCommand("gamemode spectator @a");
        context.runOnClient(client -> {
            client.options.framerateLimit().set(260);
            client.options.enableVsync().set(false);
            client.gui.hud.toggle();
        });
        this.goTo(context, world, MORNING, "14.823 87 58.499 -72.3 23", 400);

        this.measure(context, "everything", config -> {
        });
        this.measure(context, "no reflections", config -> config.specularReflections = false);
        this.measure(context, "no diffuse GI", config -> config.diffuseGi = false);
        this.measure(context, "sun only", config -> config.emissiveLights = false);
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(context, config -> {
            config.specularReflections = defaults.specularReflections;
            config.diffuseGi = defaults.diffuseGi;
            config.emissiveLights = defaults.emissiveLights;
        });
        this.goTo(context, world, NIGHT, "14.823 87 58.499 -72.3 23", 40);
        this.measure(context, "everything at night", config -> {
        });
    }

    private void measure(ClientGameTestContext context, String name, Consumer<SunflowerConfig> change) {
        // The game clears keyboard activity on its own after a while, and then draws fewer frames.
        context.getInput().pressKey(InputConstants.KEY_LSHIFT);
        this.configure(context, change);
        LOGGER.info("Benchmark: {}. The first report still has frames from before in it.", name);
        context.waitTicks(160);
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

    /** Changes settings as the settings screen does, live, and waits for the picture to settle. */
    private void configure(ClientGameTestContext context, Consumer<SunflowerConfig> change) {
        context.runOnClient(client -> change.accept(SunflowerConfig.HANDLER.instance()));
        context.waitTicks(10);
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
