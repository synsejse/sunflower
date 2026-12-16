package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.SunflowerConfigScreen;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Renders temporary worlds and saves screenshots to look at. Run it with -Psunflower.validation, or without that and
 * with -Psunflower.benchmark to only measure GPU times in the log. -Psunflower.scenes=skies,volumes leaves out all but
 * these {@link Scene}s.
 */
public class SunflowerGameTest implements FabricClientGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final Path SCREENSHOTS = Path.of(System.getProperty("sunflower.screenshotDir"));
    private static final boolean BENCHMARK = Boolean.getBoolean("sunflower.benchmark");

    /**
     * What {@code sunflower.scenes} can name. The Nether and the End belong to both skies and volumes. Foliage needs both
     * worlds.
     */
    private enum Scene {
        LANDSCAPE, SKIES, VOLUMES, CLOUDS, NIGHT_SKY, POST, NETHER, END, YARD, MOTION, LIGHTS, FILTERING,
        PORTALS_ENTITIES, MATERIALS, WATER, FOLIAGE
    }

    private static final Set<Scene> FOREST_SCENES = EnumSet.of(
            Scene.LANDSCAPE, Scene.SKIES, Scene.VOLUMES, Scene.CLOUDS, Scene.NIGHT_SKY, Scene.POST,
            Scene.NETHER, Scene.END, Scene.FOLIAGE);
    private static final Set<Scene> FLAT_SCENES = EnumSet.of(
            Scene.YARD, Scene.MOTION, Scene.LIGHTS, Scene.FILTERING, Scene.PORTALS_ENTITIES, Scene.MATERIALS,
            Scene.WATER, Scene.FOLIAGE);
    private static final Set<Scene> SCENES = parseScenes(System.getProperty("sunflower.scenes", ""));
    /** A river through woods and hills near spawn. */
    private static final String SEED = "-310887133661375858";

    /** Enough for colors that follow the biome, too. */
    private static final int ARRIVAL_TICKS = 40;
    private static final int QUIET_TICKS = 20;
    private static final int MAX_LOADING_TICKS = 260;

    private static final int DAY_TICKS = 24000;
    private static final int SUNRISE = 23600;
    private static final int EARLY_MORNING = 900;
    private static final int MORNING = 1950;
    private static final int NOON = 6000;
    private static final int GOLDEN_HOUR = 12450;
    private static final int SUNSET = 12700;
    private static final int DUSK = 13300;
    private static final int NIGHT = 18000;

    /** All of them if there are no names. */
    private static Set<Scene> parseScenes(String names) {
        if (names.isBlank()) {
            return EnumSet.allOf(Scene.class);
        }

        Set<Scene> scenes = EnumSet.noneOf(Scene.class);
        for (String name : names.split(",")) {
            scenes.add(Scene.valueOf(name.strip().toUpperCase(Locale.ROOT)));
        }
        if (scenes.contains(Scene.SKIES) || scenes.contains(Scene.VOLUMES)) {
            scenes.add(Scene.NETHER);
            scenes.add(Scene.END);
        }
        return scenes;
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        if (BENCHMARK || !Collections.disjoint(SCENES, FOREST_SCENES)) {
            this.forestWorld(context);
        }
        if (!BENCHMARK && !Collections.disjoint(SCENES, FLAT_SCENES)) {
            this.flatWorld(context);
        }
    }

    private void forestWorld(ClientGameTestContext context) {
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

            if (SCENES.contains(Scene.LANDSCAPE)) {
                this.landscape(context, world);
            }
            if (SCENES.contains(Scene.SKIES)) {
                this.overworldSkies(context, world);
            }
            if (SCENES.contains(Scene.VOLUMES)) {
                this.overworldVolumes(context, world);
            }
            if (SCENES.contains(Scene.CLOUDS)) {
                this.clouds(context, world);
            }
            if (SCENES.contains(Scene.NIGHT_SKY)) {
                this.nightSky(context, world);
            }
            // --- Milestone #5 ---
            if (SCENES.contains(Scene.POST)) {
                this.postProcessing(context, world);
            }
            if (SCENES.contains(Scene.NETHER) || SCENES.contains(Scene.END)) {
                this.otherDimensions(context, world);
            }
            if (SCENES.contains(Scene.FOLIAGE)) {
                this.foliageForest(context, world);
            }
        }
    }

    /** Comes right after the other world, whose scene must be gone. */
    private void flatWorld(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitTicks(100);
            this.screenshot(context, "second_world");
            if (SCENES.contains(Scene.YARD)) {
                this.yard(context, world);
                this.dynamicYard(context, world);
            }
            if (SCENES.contains(Scene.MOTION)) {
                this.motion(context, world);
            }
            if (SCENES.contains(Scene.LIGHTS)) {
                this.coloredLights(context, world);
                this.lightMotion(context, world);
            }
            if (SCENES.contains(Scene.FILTERING)) {
                this.filtering(context, world);
            }
            // --- Milestone #9 ---
            if (SCENES.contains(Scene.PORTALS_ENTITIES)) {
                this.portals(context, world);
                this.entityEffects(context, world);
                this.entityLights(context, world);
            }
            // --- End of Milestone #9 ---
            // --- Milestone #4 ---
            if (SCENES.contains(Scene.MATERIALS)) {
                this.materials(context, world);
                this.puddles(context, world);
            }
            // ---
            // --- Milestone #3 ---
            if (SCENES.contains(Scene.WATER)) {
                this.waterAndGlass(context, world);
            }
            // --- Milestone #7 ---
            if (SCENES.contains(Scene.FOLIAGE)) {
                this.foliageField(context, world);
            }
        }
    }

    // --- Milestone #3 ---
    /** A pool with walls of glass around, in front of and within it, seen from above, through glass and from below. */
    private void waterAndGlass(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode spectator @a");
        server.runCommand("tp @a 400.5 -50 -4.5");
        context.waitTicks(20);
        server.runCommand("fill 390 -60 2 411 -54 22 sandstone");
        server.runCommand("fill 391 -59 3 410 -54 21 water");
        server.runCommand("fill 391 -59 16 410 -56 21 sand");
        server.runCommand("fill 391 -55 19 410 -55 21 sand");
        server.runCommand("setblock 394 -59 6 sea_lantern");
        server.runCommand("setblock 405 -59 12 oak_fence[waterlogged=true]");
        // Glass within the water, a window into it, and a wall of blocks that share their frames.
        server.runCommand("fill 398 -59 10 402 -55 10 lime_stained_glass");
        server.runCommand("fill 403 -58 2 408 -55 2 glass");
        server.runCommand("fill 392 -53 5 396 -49 5 red_stained_glass");
        server.runCommand("fill 397 -53 5 399 -49 5 blue_stained_glass");
        server.runCommand("fill 400 -53 5 404 -49 5 glass");
        server.runCommand("fill 406 -53 5 409 -50 5 glass_pane");
        // Layers of every kind behind each other, and a screen for the colored light behind them.
        server.runCommand("fill 420 -60 0 432 -60 12 white_concrete");
        server.runCommand("fill 421 -59 3 423 -57 3 red_stained_glass");
        server.runCommand("fill 422 -59 5 424 -57 5 yellow_stained_glass");
        server.runCommand("fill 423 -59 7 425 -57 7 light_blue_stained_glass");
        server.runCommand("fill 427 -59 3 428 -57 3 tinted_glass");
        server.runCommand("fill 429 -59 3 430 -57 3 ice");
        server.runCommand("setblock 428 -59 6 slime_block");
        server.runCommand("setblock 430 -59 6 honey_block");
        server.runCommand("fill 426 -59 10 430 -57 10 magenta_stained_glass_pane");
        server.runCommand("setblock 428 -59 11 lantern");
        // A waterfall.
        server.runCommand("fill 414 -60 14 418 -52 18 stone");
        server.runCommand("setblock 416 -51 14 water");

        this.goTo(context, world, NOON + 1500, "400.5 -50 -3.5 0 28", 100);
        this.screenshot(context, "water_through_glass");
        this.goTo(context, world, MORNING, "409.5 -51.5 8.5 60 25", 40);
        this.screenshot(context, "water_morning");
        this.goTo(context, world, NOON, "400.5 -51 14.5 0 50", 40);
        this.screenshot(context, "water_shore_foam");
        this.goTo(context, world, GOLDEN_HOUR, "409.5 -52 12.5 90 8", 40);
        this.screenshot(context, "water_golden_hour");
        this.goTo(context, world, NOON, "405.5 -59 -2.5 0 -5", 40);
        this.screenshot(context, "water_window");
        this.goTo(context, world, NOON, "400.5 -58.5 4.5 0 15", 40);
        this.screenshot(context, "underwater_caustics");
        this.goTo(context, world, NOON, "400.5 -58.5 13.5 180 -40", 40);
        this.screenshot(context, "underwater_surface");
        this.goTo(context, world, NOON, "416.5 -56 6.5 0 10", 40);
        this.screenshot(context, "waterfall");

        this.goTo(context, world, NOON + 1500, "423.5 -57 -2.5 0 15", 40);
        this.screenshot(context, "glass_layers");
        this.goTo(context, world, NOON + 1500, "429.5 -57 -2.5 0 15", 10);
        this.screenshot(context, "glass_kinds");
        this.goTo(context, world, NIGHT, "428.5 -57 5.5 0 15", 40);
        this.screenshot(context, "glass_lantern_night");

        this.goTo(context, world, NOON + 1500, "400.5 -50 -3.5 0 28", 40);
        this.configure(context, config -> config.debugView = DebugView.SUN_SHADOW);
        this.screenshot(context, "water_debug_sun_shadow");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.waterWaves = false;
            config.waterCaustics = false;
            config.waterFoam = false;
            config.fancyGlass = false;
        });
        this.screenshot(context, "water_plain");
        this.configure(context, config -> {
            config.waterWaves = true;
            config.waterCaustics = true;
            config.waterFoam = true;
            config.fancyGlass = true;
        });
        server.runCommand("gamemode creative @a");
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

    // --- Milestone #10 ---
    /** Long floors and walls at a grazing angle with each level of filtering, then each style of the block outline. */
    private void filtering(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 300.5 -60 0.5");
        context.waitTicks(40);
        server.runCommand("fill 286 -61 2 290 -61 64 bricks");
        server.runCommand("fill 291 -61 2 295 -61 64 oak_planks");
        server.runCommand("fill 296 -61 2 300 -61 64 chiseled_stone_bricks");
        server.runCommand("fill 301 -61 2 305 -61 64 magenta_glazed_terracotta");
        server.runCommand("fill 306 -61 2 310 -61 64 iron_block");
        server.runCommand("fill 285 -60 2 285 -55 64 stone_bricks");
        server.runCommand("fill 311 -60 2 311 -58 64 oak_leaves[persistent=true]");
        // Cutouts seen along their planes, and water that flows, whose texture is turned.
        server.runCommand("fill 303 -60 12 303 -60 40 iron_bars");
        server.runCommand("fill 298 -60 12 298 -60 40 rail");
        server.runCommand("setblock 288 -59 20 water");
        context.runOnClient(client -> client.gui.hud.toggle());

        String alongFloor = "300.5 -60 0.5 0 5";
        this.goTo(context, world, NOON, alongFloor, 80);
        for (int level : new int[]{1, 2, 4, 8, 16}) {
            this.configure(context, config -> config.anisotropicFilter = level);
            this.screenshot(context, "filtering_" + level + "x");
            this.configure(context, config -> config.debugView = DebugView.ALBEDO);
            this.screenshot(context, "filtering_" + level + "x_albedo");
            this.configure(context, config -> config.debugView = DebugView.NONE);
        }
        this.configure(context, config -> config.anisotropicFilter = new SunflowerConfig().anisotropicFilter);
        this.goTo(context, world, NOON, "288.5 -60 0.5 8 0", 20);
        this.screenshot(context, "filtering_wall");
        this.goTo(context, world, NOON, "300.5 -60 4.5 0 60", 20);
        this.screenshot(context, "filtering_closeup");

        // An atlas with a single level.
        int mipLevels = context.computeOnClient(client -> client.options.mipmapLevels().get());
        this.setMipLevels(context, 0);
        this.goTo(context, world, NOON, alongFloor, 100);
        this.screenshot(context, "filtering_no_mip_levels");
        this.setMipLevels(context, mipLevels);
        context.runOnClient(client -> client.gui.hud.toggle());

        this.outlineStyles(context, world);
    }

    private void setMipLevels(ClientGameTestContext context, int levels) {
        var reload = context.computeOnClient(client -> {
            client.options.mipmapLevels().set(levels);
            client.updateMaxMipLevel(levels);
            return client.delayTextureReload();
        });
        context.waitFor(client -> reload.isDone(), 1200);
    }

    private void outlineStyles(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("tp @a 330.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("setblock 330 -60 3 quartz_block");
        server.runCommand("setblock 334 -60 3 black_concrete");
        server.runCommand("setblock 338 -60 3 oak_stairs[facing=south]");
        String[] blocks = {"bright", "dark", "stairs"};

        for (SelectionOutlineStyle style : SelectionOutlineStyle.values()) {
            this.configure(context, config -> config.selectionOutline = style);
            for (int i = 0; i < blocks.length; i++) {
                this.goTo(context, world, NOON, (330.9 + i * 4) + " -60 0.9 5 28", 10);
                this.screenshot(context, "outline_" + style.name().toLowerCase(Locale.ROOT) + "_" + blocks[i]);
            }
        }

        // From on top of the block, where some of the edges are behind the camera.
        this.goTo(context, world, NOON, "330.5 -59 3.5 0 70", 10);
        this.screenshot(context, "outline_versatile_below");
        context.getInput().pressKey(InputConstants.KEY_F10);
        context.waitTicks(20);
        this.screenshot(context, "outline_versatile_reloaded");
        this.configure(context, config -> config.selectionOutline = new SunflowerConfig().selectionOutline);
    }
    // --- Milestone #10 ---

    // --- Milestone #9 ---
    /** A Nether portal, an End portal in its frame and an End gateway, with and without their effects. */
    private void portals(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 300.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("fill 296 -60 9 299 -56 9 obsidian");
        server.runCommand("fill 297 -59 9 298 -57 9 nether_portal[axis=x]");
        server.runCommand("fill 302 -60 6 304 -60 6 end_portal_frame[facing=south,eye=true]");
        server.runCommand("fill 302 -60 10 304 -60 10 end_portal_frame[facing=north,eye=true]");
        server.runCommand("fill 301 -60 7 301 -60 9 end_portal_frame[facing=east,eye=true]");
        server.runCommand("fill 305 -60 7 305 -60 9 end_portal_frame[facing=west,eye=true]");
        server.runCommand("fill 302 -60 7 304 -60 9 end_portal");
        server.runCommand("setblock 308 -59 8 end_gateway");
        context.runOnClient(client -> client.gui.hud.toggle());

        this.goTo(context, world, MORNING, "302.5 -58 1.5 0 15", 60);
        this.screenshot(context, "portals_morning");
        this.goTo(context, world, NIGHT, "302.5 -58 1.5 0 15", 40);
        this.screenshot(context, "portals_night");
        this.configure(context, config -> config.portalEdgeEffect = false);
        this.screenshot(context, "portals_no_edges");
        this.configure(context, config -> config.specialPortals = false);
        this.screenshot(context, "portals_plain");
        this.configure(context, config -> {
            config.specialPortals = true;
            config.portalEdgeEffect = true;
        });

        this.goTo(context, world, NIGHT, "297.6 -59.6 6.5 15 5", 20);
        this.screenshot(context, "nether_portal_closeup");
        this.goTo(context, world, NIGHT, "303.5 -58.5 4.5 0 45", 20);
        this.screenshot(context, "end_portal_closeup");
        this.goTo(context, world, NIGHT, "308.5 -59.8 4.5 0 0", 20);
        this.screenshot(context, "end_gateway_closeup");
    }

    /** Glints, a hurt cow, a lit TNT and a creeper about to explode, and a boat that has to stay dry. */
    private void entityEffects(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("tp @a 340.5 -60 0.5");
        context.waitTicks(20);
        String glint = "components:{\"minecraft:enchantment_glint_override\":true";
        server.runCommand("summon armor_stand 337.5 -60 5.5 {Rotation:[180f,0f],ShowArms:1b,equipment:{"
                + "head:{id:\"minecraft:diamond_helmet\"," + glint + "}},"
                + "chest:{id:\"minecraft:netherite_chestplate\"," + glint + ",\"minecraft:trim\":"
                + "{material:\"minecraft:gold\",pattern:\"minecraft:sentry\"}}},"
                + "legs:{id:\"minecraft:iron_leggings\"," + glint + "}},"
                + "mainhand:{id:\"minecraft:trident\"," + glint + "}},"
                + "offhand:{id:\"minecraft:shield\"," + glint + "}}}}");
        server.runCommand("summon item 339.5 -60 4 {Item:{id:\"minecraft:diamond_sword\"," + glint
                + "}},Motion:[0d,0d,0d],PickupDelay:32767s}");
        server.runCommand("summon cow 341.5 -60 5.5 {NoAI:1b,Tags:[\"hurt\"],Rotation:[140f,0f]}");
        server.runCommand("fill 344 -61 3 348 -61 8 water");
        server.runCommand("summon oak_boat 346.5 -60.5 5.5 {Rotation:[60f,0f]}");
        this.goTo(context, world, MORNING, "340.5 -60 0.5 0 12", 60);
        server.runCommand("damage @e[tag=hurt,limit=1] 1");
        context.waitTicks(3);
        this.screenshot(context, "entity_glint_hurt");

        this.goTo(context, world, MORNING, "337.5 -60 3 0 10", 20);
        this.screenshot(context, "glint_closeup");
        context.waitTicks(20);
        this.screenshot(context, "glint_moved");
        this.goTo(context, world, MORNING, "346.5 -58 2.5 0 45", 20);
        this.screenshot(context, "boat_closeup");

        server.runCommand("summon creeper 340 -60 5 {NoAI:1b,Fuse:200s,ignited:1b,Tags:[\"fused\"],Rotation:[180f,0f]}");
        server.runCommand("summon tnt 342.5 -60 4 {fuse:200s,Motion:[0d,0d,0d],Tags:[\"fused\"]}");
        this.goTo(context, world, MORNING, "341 -60 1.5 0 12", 160);
        // The flash is off half of the time.
        for (int shot = 0; shot < 4; shot++) {
            this.screenshot(context, "fuse_flash_" + shot);
            context.waitTicks(3);
        }
        server.runCommand("kill @e[tag=fused]");
    }

    /** A row of mobs and items that give light in the dark, then an explosion. */
    private void entityLights(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("tp @a 380.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("fill 368 -60 10 393 -57 10 white_concrete");
        server.runCommand("summon husk 370.5 -60 6.5 {NoAI:1b,HasVisualFire:1b,Rotation:[180f,0f]}");
        server.runCommand("summon blaze 374.5 -60 6.5 {NoAI:1b,Rotation:[180f,0f]}");
        server.runCommand("summon magma_cube 377.5 -60 6.5 {NoAI:1b,Size:1,Rotation:[180f,0f]}");
        server.runCommand("summon allay 380.5 -59 6.5 {NoAI:1b,Rotation:[180f,0f]}");
        server.runCommand("summon glow_squid 383.5 -60 6.5 {NoAI:1b,NoGravity:1b,Rotation:[180f,0f]}");
        server.runCommand("summon end_crystal 387.5 -60 6.5 {ShowBottom:0b}");
        server.runCommand("summon pig 391.5 -60 6.5 {NoAI:1b,Glowing:1b,Rotation:[180f,0f]}");
        server.runCommand("summon item 376 -60 3.5 {Item:{id:\"minecraft:soul_lantern\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        server.runCommand("summon item 385 -60 3.5 {Item:{id:\"minecraft:blaze_rod\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        server.runCommand("setblock 372 -60 4 oak_fence");
        this.goTo(context, world, NIGHT, "380.5 -58 -6.5 0 10", 60);
        this.screenshot(context, "entity_lights");
        this.configure(context, config -> config.entityDynamicLights = false);
        this.screenshot(context, "entity_lights_off");
        this.configure(context, config -> {
            config.entityDynamicLights = true;
            config.debugView = DebugView.RESTIR_DI;
        });
        this.screenshot(context, "entity_lights_debug");
        this.configure(context, config -> config.debugView = DebugView.NONE);

        // Far enough from the crystal, which would explode with it.
        this.goTo(context, world, NIGHT, "410.5 -58 -6.5 0 10", 40);
        server.runCommand("fill 406 -60 4 406 -58 4 stone");
        server.runCommand("summon tnt 410.5 -60 6.5 {fuse:5s,Motion:[0d,0d,0d]}");
        for (int shot = 0; shot < 6; shot++) {
            context.waitTicks(2);
            this.screenshot(context, "explosion_" + shot);
        }
        context.runOnClient(client -> client.gui.hud.toggle());
    }
    // --- End of Milestone #9 ---

    // --- Milestone #4 ---
    /** Shelves of metals, gems, ice, polished stone, ores and things that glow in part, by day and by night. */
    private void materials(ClientGameTestContext context, TestSingleplayerContext world) {
        List<String> shelves = List.of(
                "gold_block iron_block copper_block oxidized_copper netherite_block raw_gold_block anvil cauldron "
                        + "iron_bars[east=true,west=true] lantern",
                "diamond_block emerald_block lapis_block redstone_block amethyst_block budding_amethyst ice packed_ice "
                        + "blue_ice obsidian",
                "polished_andesite polished_granite polished_blackstone polished_deepslate quartz_block terracotta "
                        + "stone dirt oak_planks oak_leaves[persistent=true]",
                "iron_ore gold_ore copper_ore redstone_ore lapis_ore emerald_ore diamond_ore nether_quartz_ore "
                        + "nether_gold_ore ancient_debris",
                "deepslate_iron_ore deepslate_gold_ore gilded_blackstone crying_obsidian campfire magma_block "
                        + "furnace[lit=true,facing=north] redstone_lamp[lit=true] sculk_catalyst respawn_anchor[charges=4]");
        int left = 325;
        int front = 4;

        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("weather clear 1000000");
        server.runCommand("tp @a 320.5 -58 -3.5");
        context.waitTicks(20);
        for (int shelf = 0; shelf < shelves.size(); shelf++) {
            String[] blocks = shelves.get(shelf).split(" ");
            int y = -60 + shelf;
            int z = front + shelf;
            for (int i = 0; i < blocks.length; i++) {
                int x = left - i;
                if (shelf > 0) {
                    server.runCommand("fill " + x + " -60 " + z + " " + x + " " + (y - 1) + " " + z + " smooth_stone");
                }
                server.runCommand("setblock " + x + " " + y + " " + z + " " + blocks[i]);
            }
        }

        server.runCommand("setblock 314 -60 3 amethyst_cluster[facing=up]");
        server.runCommand("setblock 313 -60 3 brewing_stand");
        server.runCommand("fill 310 -60 4 312 -58 4 stone");
        server.runCommand("fill 310 -60 3 312 -58 3 glow_lichen[south=true]");
        server.runCommand("summon armor_stand 328.5 -60 3.5 {Rotation:[180f,0f],equipment:{"
                + "head:{id:\"minecraft:golden_helmet\"},chest:{id:\"minecraft:diamond_chestplate\"},"
                + "legs:{id:\"minecraft:iron_leggings\"},feet:{id:\"minecraft:netherite_boots\"}}}");
        server.runCommand("summon iron_golem 331.5 -60 4.5 {NoAI:1b,Rotation:[170f,0f]}");
        server.runCommand("summon enderman 334.5 -60 4.5 {NoAI:1b,Rotation:[170f,0f]}");
        server.runCommand("summon item 327 -60 1.5 {Item:{id:\"minecraft:gold_ingot\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        server.runCommand("item replace entity @a weapon.mainhand with minecraft:diamond_sword");

        this.goTo(context, world, MORNING, "320.5 -58 -3.5 0 5", 60);
        this.screenshot(context, "materials_morning");
        this.configure(context, config -> config.debugView = DebugView.SPECULAR_GI);
        this.screenshot(context, "materials_morning_reflections");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.textureRelief = true;
        });
        this.screenshot(context, "materials_morning_relief");
        this.configure(context, config -> {
            config.textureRelief = false;
            config.integratedPbr = false;
        });
        this.screenshot(context, "materials_morning_no_pbr");
        this.configure(context, config -> config.integratedPbr = true);

        this.goTo(context, world, NIGHT, "320.5 -58 -3.5 0 5", 60);
        this.screenshot(context, "materials_night");
        this.configure(context, config -> config.glowingOres = false);
        this.screenshot(context, "materials_night_no_glowing_ores");
        this.configure(context, config -> config.glowingOres = true);

        this.goTo(context, world, NIGHT, "312.5 -60 -0.5 0 10", 20);
        this.screenshot(context, "materials_night_lichen");
        this.goTo(context, world, MORNING, "331.5 -60 -0.5 0 5", 20);
        this.screenshot(context, "materials_entities");
    }

    /** A paved yard in the rain: open in the middle, with a stone roof on one side and a glass one on the other. */
    private void puddles(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("tp @a 360.5 -58 -4.5");
        context.waitTicks(20);
        server.runCommand("fill 348 -61 0 372 -61 16 stone");
        server.runCommand("fill 358 -61 0 362 -61 16 stone_bricks");
        server.runCommand("fill 348 -56 2 353 -56 14 stone");
        server.runCommand("fill 367 -56 2 372 -56 14 glass");
        server.runCommand("fill 355 -60 14 365 -57 14 red_concrete");
        server.runCommand("fill 357 -60 12 357 -59 12 gold_block");
        server.runCommand("setblock 363 -60 11 sea_lantern");

        this.goTo(context, world, MORNING, "360.5 -57 -4.5 0 18", 40);
        this.screenshot(context, "puddles_dry");

        // The rain takes a hundred ticks to set in.
        server.runCommand("weather rain 1000000");
        this.goTo(context, world, MORNING, "360.5 -57 -4.5 0 18", 160);
        this.screenshot(context, "puddles_rain");
        this.goTo(context, world, MORNING, "360.5 -60 2.5 0 45", 10);
        this.screenshot(context, "puddles_rain_closeup");
        this.goTo(context, world, MORNING, "355.5 -59 4.5 60 30", 10);
        this.screenshot(context, "puddles_stone_roof");
        this.goTo(context, world, MORNING, "365.5 -59 4.5 -60 30", 10);
        this.screenshot(context, "puddles_glass_roof");
        this.goTo(context, world, NIGHT, "360.5 -57 -4.5 0 18", 40);
        this.screenshot(context, "puddles_rain_night");

        this.configure(context, config -> config.rainPuddles = false);
        this.screenshot(context, "puddles_rain_night_off");
        this.configure(context, config -> config.rainPuddles = true);
        server.runCommand("weather clear 1000000");
    }
    // ---

    // --- Milestone #7 ---
    /** Trees with the sun behind them, below them and above. */
    private void foliageForest(ClientGameTestContext context, TestSingleplayerContext world) {
        world.getServer().runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());

        this.goTo(context, world, EARLY_MORNING, "62 78 40 -97 -4", 400);
        this.screenshot(context, "foliage_forest_backlit");
        this.configure(context, config -> config.foliageSubsurface = false);
        this.screenshot(context, "foliage_forest_backlit_solid");
        this.configure(context, config -> config.foliageSubsurface = true);

        this.goTo(context, world, GOLDEN_HOUR - 250, "120 95 40 83 4", 100);
        this.screenshot(context, "foliage_forest_evening");
        this.goTo(context, world, NOON, "62 78 40 -97 -35", 60);
        this.screenshot(context, "foliage_forest_canopy");
        context.runOnClient(client -> client.gui.hud.toggle());
    }

    /**
     * One of each kind of foliage in a meadow with the sun behind it, then in front of it, above and as the moon, and how
     * it moves in the wind. Only the plants in the hut have to stay still.
     */
    private void foliageField(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 292.5 -60 0.5");
        context.waitTicks(20);
        server.runCommand("fill 294 -60 -9 312 -60 9 short_grass");
        for (int z = -8; z <= 8; z += 4) {
            server.runCommand("setblock 303 -60 " + z + " tall_grass[half=lower]");
            server.runCommand("setblock 303 -59 " + z + " tall_grass[half=upper]");
            server.runCommand("setblock 305 -60 " + z + " sunflower[half=lower]");
            server.runCommand("setblock 305 -59 " + z + " sunflower[half=upper]");
        }
        server.runCommand("fill 296 -60 -3 296 -60 -1 poppy");
        server.runCommand("fill 296 -60 2 296 -60 3 cornflower");
        server.runCommand("setblock 298 -60 0 oak_sapling");
        server.runCommand("setblock 298 -60 4 fern");
        server.runCommand("setblock 297 -60 -5 potted_dandelion");
        server.runCommand("setblock 299 -60 -5 firefly_bush");
        server.runCommand("fill 299 -61 5 301 -61 8 farmland[moisture=7]");
        server.runCommand("fill 299 -60 5 301 -60 8 wheat[age=7]");
        server.runCommand("fill 308 -60 -8 308 -57 -5 stone");
        server.runCommand("fill 307 -60 -8 307 -57 -5 vine[east=true]");
        server.runCommand("fill 309 -60 3 309 -58 5 oak_leaves[persistent=true]");
        server.runCommand("fill 309 -60 -1 309 -58 1 cherry_leaves[persistent=true]");
        server.runCommand("place feature minecraft:oak 314 -60 -3");
        server.runCommand("place feature minecraft:birch 315 -60 5");
        context.runOnClient(client -> client.gui.hud.toggle());

        this.goTo(context, world, EARLY_MORNING, "293.5 -59.5 0.5 -90 4", 80);
        this.screenshot(context, "foliage_backlit");
        this.configure(context, config -> config.foliageSubsurface = false);
        this.screenshot(context, "foliage_backlit_solid");
        this.configure(context, config -> config.foliageSubsurface = true);
        for (DebugView view : new DebugView[]{DebugView.ALBEDO, DebugView.NORMALS, DebugView.SUN_SHADOW}) {
            this.configure(context, config -> config.debugView = view);
            this.screenshot(context, "foliage_debug_" + view.name().toLowerCase(Locale.ROOT));
        }
        this.configure(context, config -> config.debugView = DebugView.NONE);

        // Nothing but the wind moves here, so only foliage may show up. Without the noise of traced light, the
        // reprojection has to stay black but for the edges of texels and of shadows on the ground.
        this.configure(context, config -> config.debugView = DebugView.MOTION_VECTORS);
        this.screenshot(context, "foliage_wind_mv");
        this.configure(context, config -> {
            config.debugView = DebugView.MOTION_REPROJECTION;
            config.diffuseGi = false;
            config.specularReflections = false;
            config.emissiveLights = false;
            config.volumetricLight = false;
        });
        this.screenshot(context, "foliage_wind_reprojection");
        this.configure(context, config -> {
            config.diffuseGi = true;
            config.specularReflections = true;
            config.emissiveLights = true;
            config.volumetricLight = true;
            config.wavingFoliage = false;
            config.wavingLeaves = false;
            config.debugView = DebugView.MOTION_VECTORS;
        });
        this.screenshot(context, "foliage_calm_mv");
        this.configure(context, config -> {
            config.wavingFoliage = true;
            config.wavingLeaves = true;
            config.debugView = DebugView.NONE;
        });
        for (int step = 0; step < 4; step++) {
            context.waitTicks(10);
            this.screenshot(context, "foliage_wind_" + step);
        }

        this.goTo(context, world, EARLY_MORNING, "313.5 -59 0.5 90 10", 40);
        this.screenshot(context, "foliage_front_lit");
        this.goTo(context, world, NOON, "293.5 -57 0.5 -90 25", 40);
        this.screenshot(context, "foliage_noon");

        // The sun only grazes this side of the crown. The shadows on it have to move with the leaves, not come and go.
        server.runCommand("fill 324 -57 -2 328 -56 2 oak_leaves[persistent=true]");
        server.runCommand("fill 325 -55 -1 327 -54 1 oak_leaves[persistent=true]");
        this.goTo(context, world, NOON, "333 -57 0.5 90 0", 40);
        this.configure(context, config -> config.debugView = DebugView.SUN_SHADOW);
        for (int step = 0; step < 3; step++) {
            context.waitTicks(10);
            this.screenshot(context, "foliage_grazing_shadow_" + step);
        }
        this.configure(context, config -> config.debugView = DebugView.NONE);

        this.goTo(context, world, DUSK + 1000, "293.5 -59.5 0.5 -90 -4", 40);
        this.screenshot(context, "foliage_moonlit");
        server.runCommand("setblock 297 -60 0 torch");
        this.goTo(context, world, NIGHT, "293.5 -59 0.5 -90 15", 40);
        this.screenshot(context, "foliage_torch");

        // Broken and planted blocks replace the moving geometry of a section.
        server.runCommand("setblock 297 -60 0 air");
        server.runCommand("fill 295 -60 -4 297 -60 4 allium");
        this.goTo(context, world, MORNING, "293.5 -59 0.5 -90 15", 5);
        this.screenshot(context, "foliage_replanted");

        server.runCommand("fill 294 -60 14 302 -56 22 oak_planks hollow");
        server.runCommand("fill 295 -61 15 301 -61 21 grass_block");
        server.runCommand("fill 295 -60 15 301 -60 21 short_grass");
        server.runCommand("setblock 298 -57 18 lantern[hanging=true]");
        this.goTo(context, world, MORNING, "295.5 -59.5 15.5 -45 10", 40);
        this.configure(context, config -> config.debugView = DebugView.MOTION_VECTORS);
        this.screenshot(context, "foliage_indoors_mv");
        this.configure(context, config -> config.debugView = DebugView.NONE);
        this.screenshot(context, "foliage_indoors");

        context.getInput().pressKey(InputConstants.KEY_F10);
        context.waitTicks(20);
        this.goTo(context, world, MORNING, "293.5 -59.5 0.5 -90 4", 40);
        this.screenshot(context, "foliage_reloaded");
        context.runOnClient(client -> client.gui.hud.toggle());
    }
    // --- Milestone #7 end ---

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
        this.measure(context, "no clouds", config -> config.clouds = false);
        this.measure(context, "no volumetrics", config -> {
            config.volumetricLight = false;
            config.coloredLightFog = false;
        });
        this.measure(context, "no reflections", config -> config.specularReflections = false);
        this.measure(context, "no diffuse GI", config -> config.diffuseGi = false);
        this.measure(context, "sun only", config -> config.emissiveLights = false);
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(context, config -> {
            config.clouds = defaults.clouds;
            config.volumetricLight = defaults.volumetricLight;
            config.coloredLightFog = defaults.coloredLightFog;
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

    /** The sky through a day, the moon's phases and bad weather, above the landscape and in its light. */
    private void overworldSkies(ClientGameTestContext context, TestSingleplayerContext world) {
        String overForest = "14.823 87 58.499 -72.3 10";
        context.runOnClient(client -> client.gui.hud.toggle());
        this.goTo(context, world, SUNRISE, "14.823 110 58.499 -90 0", 100);
        this.screenshot(context, "sky_sunrise");
        this.goTo(context, world, NOON, "14.823 100 58.499 0 -35", 40);
        this.screenshot(context, "sky_noon_sun");
        this.goTo(context, world, NOON, overForest, 40);
        this.screenshot(context, "sky_noon_forest");
        this.goTo(context, world, GOLDEN_HOUR, overForest, 20);
        this.screenshot(context, "sky_golden_hour_forest");
        this.goTo(context, world, GOLDEN_HOUR, "14.823 135 58.499 90 0", 40);
        this.screenshot(context, "sky_golden_hour_sun");
        this.goTo(context, world, SUNSET, "14.823 135 58.499 90 0", 10);
        this.screenshot(context, "sky_sunset");
        this.goTo(context, world, DUSK, "14.823 135 58.499 90 0", 10);
        this.screenshot(context, "sky_dusk");
        this.goTo(context, world, NIGHT, overForest, 20);
        this.screenshot(context, "sky_midnight_forest");
        this.goTo(context, world, NIGHT, "14.823 100 58.499 0 -32", 20);
        this.screenshot(context, "sky_midnight_moon");

        int fov = context.computeOnClient(client -> client.options.fov().get());
        context.runOnClient(client -> client.options.fov().set(30));
        for (int phase = 0; phase < 8; phase++) {
            this.goTo(context, world, NIGHT + phase * DAY_TICKS, "14.823 100 58.499 0 -50", 10);
            this.screenshot(context, "sky_moon_phase_" + phase);
        }
        context.runOnClient(client -> client.options.fov().set(fov));

        // Weather takes 100 ticks to come and go.
        world.getServer().runCommand("weather rain 1000000");
        this.goTo(context, world, NOON, overForest, 120);
        this.screenshot(context, "sky_rain_forest");
        this.goTo(context, world, GOLDEN_HOUR, "14.823 135 58.499 90 0", 40);
        this.screenshot(context, "sky_rain_sun");
        world.getServer().runCommand("weather thunder 1000000");
        this.goTo(context, world, NOON, overForest, 120);
        this.screenshot(context, "sky_thunder_forest");
        world.getServer().runCommand("weather clear 1000000");
        context.runOnClient(client -> client.gui.hud.toggle());
    }

    /** Lightshafts, smoke, haze and the glow around lights at all times of day, in rain, under water and in a cave. */
    private void overworldVolumes(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());

        String underTrees = "62 78 40 -97 -4";
        this.goTo(context, world, SUNRISE + 300, underTrees, 400);
        this.screenshot(context, "fog_sunrise_shafts");
        this.configure(context, config -> config.lightshaftSmoke = false);
        this.screenshot(context, "fog_sunrise_no_smoke");
        this.configure(context, config -> config.volumetricLight = false);
        this.screenshot(context, "fog_sunrise_no_volumetrics");
        this.configure(context, config -> config.fog = false);
        this.screenshot(context, "fog_sunrise_nothing");
        this.configure(context, config -> {
            config.fog = true;
            config.volumetricLight = true;
            config.lightshaftSmoke = true;
            config.debugView = DebugView.VOLUMETRICS;
        });
        this.screenshot(context, "fog_sunrise_debug");
        this.configure(context, config -> config.debugView = DebugView.NONE);

        this.goTo(context, world, GOLDEN_HOUR - 250, "120 95 40 83 4", 100);
        this.screenshot(context, "fog_golden_hour_forest");
        this.goTo(context, world, NOON, "14.823 87 58.499 -72.3 10", 60);
        this.screenshot(context, "fog_noon");
        this.goTo(context, world, NOON, underTrees, 40);
        this.screenshot(context, "fog_noon_shafts");
        this.goTo(context, world, NIGHT - 3000, underTrees, 40);
        this.screenshot(context, "fog_night_shafts");
        this.goTo(context, world, NOON, "24 60 61 0 -25", 40);
        this.screenshot(context, "fog_under_water");

        server.runCommand("weather rain 1000000");
        this.goTo(context, world, MORNING, "14.823 87 58.499 -72.3 10", 120);
        this.screenshot(context, "fog_rain");
        this.goTo(context, world, MORNING, underTrees, 40);
        this.screenshot(context, "fog_rain_shafts");
        server.runCommand("weather clear 1000000");

        // Only the camera's own biome counts.
        server.runCommand("fillbiome 54 70 32 70 86 48 minecraft:pale_garden");
        this.goTo(context, world, NIGHT - 3000, underTrees, 60);
        this.screenshot(context, "fog_pale_garden_night");

        // The river is shallow, so this makes it deep.
        server.runCommand("fill 10 36 50 50 62 78 water");
        this.goTo(context, world, NOON, "30 42 54 10 -12", 140);
        this.screenshot(context, "fog_deep_water");
        this.configure(context, config -> config.volumetricLight = false);
        this.screenshot(context, "fog_deep_water_no_beams");
        this.configure(context, config -> config.volumetricLight = true);

        // A cave 110 blocks long, lit in front only.
        server.runCommand("tp @a 60 20 60");
        context.waitTicks(40);
        server.runCommand("fill 10 12 54 119 23 70 deepslate hollow");
        server.runCommand("fill 11 13 55 118 22 69 cave_air");
        server.runCommand("setblock 22 13 58 torch");
        server.runCommand("setblock 30 21 64 chain");
        server.runCommand("setblock 30 20 64 soul_lantern[hanging=true]");
        server.runCommand("fill 36 12 57 41 12 61 lava");
        server.runCommand("setblock 46 18 69 glowstone");
        server.runCommand("setblock 54 13 60 sea_lantern");
        server.runCommand("fill 26 13 60 26 22 60 deepslate_bricks");
        server.runCommand("fill 70 13 62 72 22 64 deepslate_bricks");
        this.goTo(context, world, NOON, "13 17 62 -90 4", 100);
        this.screenshot(context, "fog_cave");
        this.configure(context, config -> config.debugView = DebugView.VOLUMETRICS);
        this.screenshot(context, "fog_cave_debug");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.coloredLightFog = false;
        });
        this.screenshot(context, "fog_cave_no_glow");
        this.configure(context, config -> config.fog = false);
        this.screenshot(context, "fog_cave_nothing");
        this.configure(context, config -> {
            config.coloredLightFog = true;
            config.fog = true;
        });
        context.getInput().pressKey(InputConstants.KEY_F10);
        context.waitTicks(20);
        this.screenshot(context, "fog_cave_reloaded");

        server.runCommand("gamemode creative @a");
        server.runCommand("effect give @a darkness 20 0 true");
        this.goTo(context, world, NOON, "13 13 62 -90 4", 60);
        this.screenshot(context, "fog_darkness");
        server.runCommand("effect clear @a");
        server.runCommand("fill 12 13 60 16 16 64 powder_snow");
        context.waitTicks(10);
        this.screenshot(context, "fog_powder_snow");
        server.runCommand("fill 12 13 60 16 16 64 cave_air");
        server.runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());
    }

    // --- Milestone #6 ---
    /** Clouds through a day and in bad weather, from below, above and among them, in reflections, and their shadows. */
    private void clouds(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());

        String overForest = "14.823 87 58.499 -72.3 -12";
        String towardsSunset = "14.823 135 58.499 90 -8";
        this.goTo(context, world, NOON, overForest, 400);
        this.screenshot(context, "clouds_noon");
        this.configure(context, config -> config.clouds = false);
        this.screenshot(context, "clouds_noon_off");
        this.configure(context, config -> config.clouds = true);
        this.goTo(context, world, NOON, "14.823 100 58.499 0 -40", 20);
        this.screenshot(context, "clouds_noon_sun");
        this.goTo(context, world, MORNING, "14.823 100 58.499 -90 -20", 20);
        this.screenshot(context, "clouds_morning");
        this.goTo(context, world, SUNRISE, "14.823 135 58.499 -90 -8", 20);
        this.screenshot(context, "clouds_sunrise");
        this.goTo(context, world, GOLDEN_HOUR, towardsSunset, 20);
        this.screenshot(context, "clouds_golden_hour");
        this.goTo(context, world, SUNSET, towardsSunset, 10);
        this.screenshot(context, "clouds_sunset");
        this.goTo(context, world, NIGHT, "14.823 100 58.499 0 -25", 20);
        this.screenshot(context, "clouds_night_moon");

        // A tower stands in for a mountain: it hides what is behind it and vanishes in what is before it.
        server.runCommand("fill 60 100 80 67 240 87 stone");
        this.goTo(context, world, NOON, "14.823 110 58.499 -62 -40", 40);
        this.screenshot(context, "clouds_behind_tower");
        this.goTo(context, world, NOON, "14.823 192 58.499 -62 0", 20);
        this.screenshot(context, "clouds_inside");
        this.goTo(context, world, NOON, "14.823 290 58.499 -62 25", 20);
        this.screenshot(context, "clouds_above");
        this.goTo(context, world, GOLDEN_HOUR, "14.823 230 58.499 90 5", 20);
        this.screenshot(context, "clouds_above_golden_hour");
        server.runCommand("fill 60 100 80 67 240 87 air");

        this.configure(context, config -> config.defaultRoughness = 0.05f);
        this.goTo(context, world, NOON, "14.823 87 58.499 -72.3 23", 40);
        this.screenshot(context, "clouds_reflected");
        this.configure(context, config -> config.debugView = DebugView.SPECULAR_GI);
        this.screenshot(context, "clouds_reflected_debug");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.defaultRoughness = new SunflowerConfig().defaultRoughness;
            config.cloudShadows = true;
        });
        this.goTo(context, world, NOON, "14.823 150 58.499 -72.3 35", 20);
        this.screenshot(context, "clouds_shadows");
        this.configure(context, config -> config.debugView = DebugView.SUN_SHADOW);
        this.screenshot(context, "clouds_shadows_debug");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.cloudShadows = false;
            config.cloudAltitude = 128;
        });
        this.goTo(context, world, NOON, overForest, 20);
        this.screenshot(context, "clouds_low_altitude");
        this.configure(context, config -> config.cloudAltitude = new SunflowerConfig().cloudAltitude);

        // Weather takes 100 ticks to come and go.
        server.runCommand("weather rain 1000000");
        this.goTo(context, world, NOON, overForest, 120);
        this.screenshot(context, "clouds_rain");
        this.goTo(context, world, GOLDEN_HOUR, towardsSunset, 20);
        this.screenshot(context, "clouds_rain_golden_hour");
        this.goTo(context, world, NOON, "14.823 290 58.499 -62 25", 20);
        this.screenshot(context, "clouds_rain_above");
        server.runCommand("weather thunder 1000000");
        this.goTo(context, world, NOON, overForest, 120);
        this.screenshot(context, "clouds_thunder");
        server.runCommand("weather clear 1000000");
        context.waitTicks(120);
        context.runOnClient(client -> client.gui.hud.toggle());
    }
    // --- End of milestone #6 ---

    // --- Milestone #8 ---
    /**
     * Stars, nebulae, aurora, snow, a sandstorm, rain and a rainbow, above a platform in the sky. It has a pool, a roof,
     * leaves and a window to look at them from, and its biome changes. The End's flash is in {@link #end}.
     */
    private void nightSky(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        server.runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());

        String overPool = "202 152 190 0 4";
        String toZenith = "202 152 190 180 -50";
        String inTheOpen = "202 152 192 0 0";
        String underRoof = "194 152 206 -90 0";
        this.goTo(context, world, NIGHT, overPool, 200);
        server.runCommand("fill 184 149 184 220 150 220 grass_block");
        server.runCommand("fill 198 150 196 208 150 204 water");
        server.runCommand("fill 188 155 200 196 155 212 oak_planks");
        server.runCommand("fill 210 155 200 218 155 212 oak_leaves[persistent=true]");
        server.runCommand("fill 197 151 208 197 154 212 red_stained_glass");
        server.runCommand("setblock 206 151 208 lantern");

        // Each night has its own nebulae. None of these has a full moon, which would bring an aurora to snowy biomes.
        server.runCommand("fillbiome 184 148 184 220 164 220 plains");
        for (int day = 1; day <= 3; day++) {
            this.goTo(context, world, NIGHT + day * DAY_TICKS, toZenith, 60);
            this.screenshot(context, "night_sky_nebulae_" + day);
        }
        this.configure(context, config -> config.nightNebulae = false);
        this.screenshot(context, "night_sky_no_nebulae");
        this.configure(context, config -> config.stars = false);
        this.screenshot(context, "night_sky_nothing");
        this.configure(context, config -> {
            config.stars = true;
            config.nightNebulae = true;
        });
        this.goTo(context, world, NIGHT + DAY_TICKS, overPool, 40);
        this.screenshot(context, "night_sky_pool");
        float roughness = SunflowerConfig.HANDLER.instance().defaultRoughness;
        this.configure(context, config -> config.defaultRoughness = 0.15F);
        this.screenshot(context, "night_sky_glossy");
        this.configure(context, config -> config.defaultRoughness = roughness);

        server.runCommand("fillbiome 184 148 184 220 164 220 snowy_plains");
        this.goTo(context, world, NIGHT, "202 152 190 180 -35", 100);
        this.screenshot(context, "night_sky_aurora");
        this.goTo(context, world, NIGHT, overPool, 20);
        this.screenshot(context, "night_sky_aurora_pool");
        this.configure(context, config -> config.aurora = false);
        this.screenshot(context, "night_sky_no_aurora");
        this.configure(context, config -> config.aurora = true);

        // Weather takes 100 ticks to come and go.
        server.runCommand("weather rain 1000000");
        this.goTo(context, world, NOON, inTheOpen, 140);
        this.screenshot(context, "weather_snow");
        this.goTo(context, world, NIGHT, inTheOpen, 20);
        this.screenshot(context, "weather_snow_night");
        server.runCommand("fillbiome 184 148 184 220 164 220 desert");
        this.goTo(context, world, NOON, inTheOpen, 100);
        this.screenshot(context, "weather_sandstorm");

        server.runCommand("fillbiome 184 148 184 220 164 220 plains");
        this.goTo(context, world, NOON, inTheOpen, 100);
        this.screenshot(context, "weather_rain");
        this.configure(context, config -> config.weatherEffects = false);
        this.screenshot(context, "weather_rain_off");
        this.configure(context, config -> config.weatherEffects = true);
        this.goTo(context, world, NOON, "202 152 192 0 -60", 10);
        this.screenshot(context, "weather_rain_upwards");
        this.goTo(context, world, NOON, underRoof, 20);
        this.screenshot(context, "weather_rain_from_under_roof");
        this.goTo(context, world, NOON, "214 152 206 90 0", 20);
        this.screenshot(context, "weather_rain_from_under_leaves");
        this.goTo(context, world, NOON, "192 152 210 -90 0", 20);
        this.screenshot(context, "weather_rain_through_glass");
        this.goTo(context, world, NIGHT, inTheOpen, 20);
        this.screenshot(context, "weather_rain_night");

        // The ground dries with a half-life of 600 ticks, so the rainbow outlasts the rain.
        context.waitTicks(900);
        server.runCommand("weather clear 1000000");
        this.goTo(context, world, GOLDEN_HOUR - 1250, "202 152 206 -90 -10", 160);
        this.screenshot(context, "night_sky_rainbow");
        this.configure(context, config -> config.rainbows = false);
        this.screenshot(context, "night_sky_no_rainbow");
        this.configure(context, config -> config.rainbows = true);
        context.runOnClient(client -> client.gui.hud.toggle());
    }
    // --- End of milestone #8 ---

    // --- Milestone #5 ---
    /** Bloom, bloom fog, distant lights and color grading, each with and without, then bloom in other surroundings. */
    private void postProcessing(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        SunflowerConfig defaults = new SunflowerConfig();
        server.runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());

        // Lights on a platform close by, and more on pillars in a row that leads away over 110 blocks.
        this.goTo(context, world, NIGHT, "0 141 60 -90 8", 400);
        server.runCommand("fill 5 139 50 14 139 70 polished_blackstone");
        server.runCommand("setblock 8 140 54 torch");
        server.runCommand("setblock 8 140 56 lantern");
        server.runCommand("setblock 9 140 58 glowstone");
        server.runCommand("setblock 8 140 60 soul_lantern");
        server.runCommand("setblock 9 140 62 sea_lantern");
        server.runCommand("setblock 8 140 64 redstone_torch");
        server.runCommand("setblock 9 140 66 crying_obsidian");
        server.runCommand("fill 11 139 56 12 139 64 lava");
        for (int distance = 40; distance <= 110; distance += 10) {
            server.runCommand("fill %1$d 139 48 %1$d 139 74 polished_blackstone".formatted(distance));
            server.runCommand("setblock %d 140 50 torch".formatted(distance));
            server.runCommand("setblock %d 140 54 soul_torch".formatted(distance));
            server.runCommand("setblock %d 140 66 lantern".formatted(distance));
            server.runCommand("setblock %d 140 70 redstone_torch".formatted(distance));
        }

        this.goTo(context, world, NIGHT, "0 142 60 -90 12", 60);
        this.screenshot(context, "post_lights");
        this.configure(context, config -> config.bloomStrength = 0.32f);
        this.screenshot(context, "post_lights_strong_bloom");
        this.configure(context, config -> {
            config.bloomStrength = defaults.bloomStrength;
            config.bloom = false;
        });
        this.screenshot(context, "post_lights_no_bloom");
        this.configure(context, config -> config.bloom = true);
        context.getInput().pressKey(InputConstants.KEY_F10);
        context.waitTicks(20);
        this.screenshot(context, "post_lights_reloaded");

        int fov = context.computeOnClient(client -> client.options.fov().get());
        context.runOnClient(client -> client.options.fov().set(30));
        this.goTo(context, world, NIGHT, "0 146 60 -90 4", 20);
        this.screenshot(context, "post_distant_lights");
        this.configure(context, config -> config.distantLightBokeh = false);
        this.screenshot(context, "post_distant_lights_no_bokeh");
        this.configure(context, config -> {
            config.distantLightBokeh = true;
            config.bloomFog = false;
        });
        this.screenshot(context, "post_distant_lights_no_bloom_fog");
        this.configure(context, config -> config.bloomFog = true);
        context.runOnClient(client -> client.options.fov().set(fov));

        String overForest = "14.823 87 58.499 -72.3 10";
        this.goTo(context, world, NOON, overForest, 60);
        this.screenshot(context, "post_grading");
        this.configure(context, config -> config.saturation = 1);
        this.screenshot(context, "post_grading_saturation_100");
        this.configure(context, config -> config.saturation = 0);
        this.screenshot(context, "post_grading_saturation_0");
        this.configure(context, config -> {
            config.saturation = defaults.saturation;
            config.vignette = false;
        });
        this.screenshot(context, "post_grading_no_vignette");
        this.configure(context, config -> {
            config.vignette = true;
            config.sharpening = false;
        });
        this.screenshot(context, "post_grading_no_sharpening");
        this.configure(context, config -> {
            config.sharpening = true;
            config.debugView = DebugView.ALBEDO;
        });

        // Debug views must look the same whatever the settings are.
        this.screenshot(context, "post_debug_albedo");
        this.configure(context, config -> config.saturation = 0);
        this.screenshot(context, "post_debug_albedo_saturation_0");
        this.configure(context, config -> {
            config.saturation = defaults.saturation;
            config.debugView = DebugView.NONE;
        });

        // The smallest tiles of the bloom need another level on a larger screen.
        context.takeScreenshot(TestScreenshotOptions.of("post_grading_1440p").withDestinationDir(SCREENSHOTS)
                .withSize(2560, 1440));

        this.goTo(context, world, NOON, "14.823 100 58.499 0 -35", 40);
        this.screenshot(context, "post_noon_sun");
        this.goTo(context, world, SUNSET, "14.823 135 58.499 90 0", 40);
        this.screenshot(context, "post_sunset");
        this.configure(context, config -> config.bloomFog = false);
        this.screenshot(context, "post_sunset_no_bloom_fog");
        this.configure(context, config -> config.bloomFog = true);

        server.runCommand("weather rain 1000000");
        this.goTo(context, world, NIGHT, "0 142 60 -90 12", 160);
        this.screenshot(context, "post_lights_rain");
        server.runCommand("weather clear 1000000");

        this.goToDimension(context, world, "the_nether", "-96 94 -96 315 4");
        this.screenshot(context, "post_nether");
        this.configure(context, config -> config.bloomFog = false);
        this.screenshot(context, "post_nether_no_bloom_fog");
        this.configure(context, config -> config.bloom = false);
        this.screenshot(context, "post_nether_no_bloom");
        this.configure(context, config -> {
            config.bloom = true;
            config.bloomFog = true;
        });

        server.runCommand("time set " + NOON);
        this.goToDimension(context, world, "overworld", overForest);
        context.runOnClient(client -> client.gui.hud.toggle());
    }
    // --- End of milestone #5 ---

    /** The Nether's biomes and the End, with their fog, storm and beams, then the Overworld, whose scene must be whole. */
    private void otherDimensions(ClientGameTestContext context, TestSingleplayerContext world) {
        world.getServer().runCommand("gamemode spectator @a");
        context.runOnClient(client -> client.gui.hud.toggle());
        if (SCENES.contains(Scene.NETHER)) {
            this.nether(context, world);
        }
        if (SCENES.contains(Scene.END)) {
            this.end(context, world);
        }

        world.getServer().runCommand("time set " + NOON);
        this.goToDimension(context, world, "overworld", "14.823 87 58.499 -72.3 10");
        this.screenshot(context, "overworld_again");
        context.runOnClient(client -> client.gui.hud.toggle());
    }

    private void nether(ClientGameTestContext context, TestSingleplayerContext world) {
        this.goToDimension(context, world, "the_nether", "-96 94 -96 315 4");
        this.screenshot(context, "nether_wastes");
        this.configure(context, config -> config.debugView = DebugView.VOLUMETRICS);
        this.screenshot(context, "nether_wastes_debug");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.volumetricLight = false;
        });
        this.screenshot(context, "nether_wastes_no_storm");
        this.configure(context, config -> {
            config.fog = false;
            config.coloredLightFog = false;
        });
        this.screenshot(context, "nether_wastes_nothing");
        this.configure(context, config -> {
            config.volumetricLight = true;
            config.fog = true;
            config.coloredLightFog = true;
        });

        this.goToDimension(context, world, "the_nether", "-8 37 40 225 4");
        this.screenshot(context, "nether_soul_sand_valley");
        this.goToDimension(context, world, "the_nether", "-8 60 40 225 4");
        this.screenshot(context, "nether_soul_sand_valley_storm");
        this.goToDimension(context, world, "the_nether", "-128 84 -56 0 8");
        this.screenshot(context, "nether_basalt_deltas");
        this.goToDimension(context, world, "the_nether", "-232 48 -320 135 8");
        this.screenshot(context, "nether_warped_forest");
        this.goToDimension(context, world, "the_nether", "240 38 -184 135 4");
        this.screenshot(context, "nether_crimson_forest");
    }

    private void end(ClientGameTestContext context, TestSingleplayerContext world) {
        // Flashes come every 600 ticks, and none is near this time.
        world.getServer().runCommand("time set " + NOON);
        this.goToDimension(context, world, "the_end", "70 80 0 90 5");
        this.screenshot(context, "end_shadows");
        this.goToDimension(context, world, "the_end", "58 88 -58 45 12");
        this.screenshot(context, "end_island");
        this.goToDimension(context, world, "the_end", "0 75 60 180 -30");
        this.screenshot(context, "end_stars");

        this.goToDimension(context, world, "the_end", "90 75 0 -60 -2");
        this.screenshot(context, "end_void");
        this.configure(context, config -> config.debugView = DebugView.VOLUMETRICS);
        this.screenshot(context, "end_void_debug");
        this.configure(context, config -> {
            config.debugView = DebugView.NONE;
            config.volumetricLight = false;
        });
        this.screenshot(context, "end_void_no_beams");
        this.configure(context, config -> config.volumetricLight = true);

        // At its brightest about now.
        world.getServer().runCommand("time set " + (NOON + 250));
        context.waitTicks(10);
        String towardsFlash = context.computeOnClient(client -> {
            var flash = client.level.endFlashState();
            return flash.getYAngle() + " " + flash.getXAngle();
        });
        this.goToDimension(context, world, "the_end", "90 75 0 " + towardsFlash);
        this.screenshot(context, "end_flash");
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

    /** Waits until all terrain around the new place is there, which takes much longer in some places than in others. */
    private void goToDimension(ClientGameTestContext context, TestSingleplayerContext world, String dimension,
                               String pose) {
        world.getServer().runCommand("execute in minecraft:" + dimension + " run tp @a " + pose);
        context.waitTicks(ARRIVAL_TICKS);

        int sections = 0;
        int quietTicks = 0;
        for (int tick = 0; tick < MAX_LOADING_TICKS && quietTicks < QUIET_TICKS; tick++) {
            context.waitTick();
            int current = context.computeOnClient(client -> SunflowerRenderer.instance().stats().blas().blasCount());
            quietTicks = current == sections ? quietTicks + 1 : 0;
            sections = current;
        }
    }

    private void screenshot(ClientGameTestContext context, String name) {
        context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS));
    }
}
