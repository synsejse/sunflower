package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.util.Locale;

/** Blocks and items that give light. */
final class LightScenes extends SceneGroup {
    LightScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** The grid sees a lamp open only to the sky above the build limit, and none inside a sealed lava pool. */
    void exposedLights() {
        this.run("gamemode spectator @a");
        int top = this.context.computeOnClient(client -> client.level.getMaxY());
        this.goTo(NOON, "200 " + (top + 4) + " -6 0 45", 30);
        String atTop = "execute positioned 200 " + top + " 0 run ";
        this.run(atTop + "fill ~-1 ~-1 ~-1 ~1 ~ ~1 stone");
        this.run(atTop + "setblock ~ ~ ~ glowstone");
        this.context.waitTicks(30);
        int exposed = this.context.computeOnClient(
                client -> SunflowerRenderer.instance().stats().lights().emitterCount());
        if (exposed != 1) {
            throw new AssertionError("Expected one lamp at the build limit, got " + exposed);
        }

        this.run(atTop + "fill ~-2 ~-4 ~-2 ~2 ~ ~2 stone");
        this.run(atTop + "fill ~-1 ~-3 ~-1 ~1 ~-1 ~1 lava");
        this.run(atTop + "setblock ~ ~-2 ~ glowstone");
        this.context.waitTicks(30);
        int buried = this.context.computeOnClient(
                client -> SunflowerRenderer.instance().stats().lights().emitterCount());
        if (buried != 0) {
            throw new AssertionError("Expected no visible lights in sealed lava, got " + buried);
        }
        this.run(atTop + "fill ~-2 ~-4 ~-2 ~2 ~ ~2 air");
    }

    /** A windowless hall with one of each kind of light, pillars and mobs that shade them, and every setting for it. */
    void coloredLights() {
        this.run("gamemode creative @a");
        this.run("tp @a 200.5 -60 -6.5");
        this.context.waitTicks(20);
        this.run("fill 189 -61 -9 212 -54 16 stone_bricks hollow");
        this.run("fill 190 -61 -8 211 -61 15 smooth_stone");
        this.run("fill 189 -60 -8 189 -55 15 red_concrete");
        this.run("fill 212 -60 -8 212 -55 15 lime_concrete");
        this.run("fill 197 -60 3 197 -55 3 quartz_pillar");
        this.run("fill 204 -60 3 204 -55 3 quartz_pillar");
        this.run("setblock 194 -60 5 torch");
        this.run("setblock 190 -58 9 wall_torch[facing=east]");
        this.run("setblock 199 -60 9 soul_lantern");
        this.run("setblock 207 -55 2 lantern[hanging=true]");
        this.run("setblock 208 -60 8 sea_lantern");
        this.run("setblock 202 -60 1 redstone_torch");
        this.run("fill 201 -61 11 206 -61 13 lava");
        this.run("setblock 193 -60 12 glowstone");
        this.run("setblock 197 -60 13 respawn_anchor[charges=4]");
        this.run("setblock 210 -60 12 copper_torch");
        this.run("setblock 201 -60 5 oak_fence");
        this.run("setblock 195 -60 2 red_stained_glass");
        this.run("setblock 206 -60 5 oak_leaves[persistent=true]");
        this.run("summon cow 199.5 -60 6.5 {NoAI:1b,Rotation:[140f,0f]}");
        this.run("summon villager 203.5 -60 8.5 {NoAI:1b,Rotation:[180f,0f]}");
        this.toggleHud();
        this.goTo(NOON, "200.5 -59 -6.5 0 12", 80);
        this.screenshot("lights");
        this.configure(config -> config.hueKeeping = 1);
        this.screenshot("lights_hues_kept");
        this.configure(config -> config.hueKeeping = 0);

        this.configure(config -> config.emissiveLights = false);
        this.screenshot("lights_vanilla_levels");
        this.configure(config -> config.emissiveLights = true);
        this.configure(config -> config.diffuseGi = false);
        this.screenshot("lights_direct_only");
        this.configure(config -> config.specularReflections = false);
        this.screenshot("lights_direct_diffuse_only");
        this.configure(config -> config.emissiveLights = false);
        this.screenshot("lights_nothing_traced");
        this.configure(config -> {
            config.emissiveLights = true;
            config.diffuseGi = true;
            config.specularReflections = true;
        });
        this.reloadShaders();
        this.screenshot("lights_reloaded");

        for (DebugView view : new DebugView[]{DebugView.RESTIR_DI, DebugView.DIFFUSE_GI, DebugView.SPECULAR_GI,
                DebugView.RADIANCE_CACHE}) {
            this.configure(config -> config.debugView = view);
            this.screenshot("lights_debug_" + view.name().toLowerCase(Locale.ROOT));
        }
        this.configure(config -> config.debugView = DebugView.NONE);
        this.denoiserShots("lights");
        // One without the other runs another method of NRD's.
        this.configure(config -> config.denoiseSpecular = false);
        this.screenshot("lights_denoised_diffuse_only");
        this.configure(config -> {
            config.denoiseSpecular = true;
            config.denoiseDiffuse = false;
        });
        this.screenshot("lights_denoised_specular_only");
        this.configure(config -> config.denoiseDiffuse = true);

        this.configure(config -> config.defaultRoughness = 0.15f);
        this.screenshot("lights_glossy");
        this.configure(config -> config.debugView = DebugView.SPECULAR_GI);
        this.screenshot("lights_glossy_specular");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.defaultRoughness = new SunflowerConfig().defaultRoughness;
        });

        this.goTo(NOON, "194.5 -59 1.5 0 30", 30);
        this.screenshot("lights_torch_closeup");
        this.goTo(NOON, "203.5 -59 6.5 0 25", 30);
        this.screenshot("lights_lava_closeup");
        this.configure(config -> config.hueKeeping = 1);
        this.screenshot("lights_lava_closeup_hues_kept");
        this.configure(config -> config.hueKeeping = 0);

        this.toggleHud();
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        this.goTo(NOON, "200.5 -59 -6.5 0 12", 30);
        this.screenshot("lights_f3");
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));
    }

    /**
     * A passage that daylight only gets into around two corners, and next to it a sealed room that none may get into,
     * not even through the radiance cache. All walls are one block thick. In the end a window and a lamp in there must
     * leave no light behind. Each view with the radiance cache, with a single bounce, and what the cache knows.
     */
    void bouncingLight() {
        this.run("fill 270 -61 0 282 -55 12 white_concrete");
        this.run("fill 271 -60 1 273 -56 11 air");
        this.run("fill 274 -60 9 277 -56 11 air");
        this.run("fill 275 -60 1 277 -56 8 air");
        this.run("fill 271 -60 0 273 -56 0 air");
        this.run("fill 279 -60 1 281 -56 11 air");
        this.run("fill 274 -60 5 274 -56 7 red_concrete");
        this.run("setblock 276 -60 3 polished_andesite");
        this.run("gamemode spectator @a");
        this.toggleHud();

        this.bouncingLightShots("around_corner", "276.5 -58.5 10.5 180 10");
        this.bouncingLightShots("sealed_room", "280.5 -58.5 10.5 180 10");
        this.bouncingLightShots("entrance", "272.5 -58 -6.5 0 5");

        // Glass has to color the light of the sky, and none of it may stay once the roof is closed again.
        this.run("fill 279 -55 2 281 -55 4 red_stained_glass");
        this.run("fill 279 -55 6 281 -55 8 blue_stained_glass");
        this.bouncingLightShots("stained_glass", "280.5 -58.5 10.5 180 10");
        this.run("fill 279 -55 1 281 -55 11 white_concrete");
        this.context.waitTicks(10);
        this.screenshot("bounces_roof_closed");
        this.run("setblock 280 -59 4 glowstone");
        this.context.waitTicks(20);
        this.run("setblock 280 -59 4 air");
        this.bouncingLightShots("lamp_taken_away", "280.5 -58.5 10.5 180 10");
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private void bouncingLightShots(String name, String pose) {
        this.goTo(NOON, pose, 40);
        this.screenshot("bounces_" + name);
        this.configure(config -> config.debugView = DebugView.RADIANCE_CACHE);
        this.screenshot("bounces_" + name + "_cache");
        this.configure(config -> config.debugView = DebugView.NONE);
    }

    /** Hands and what they hold, by day and beside a fire at night. Vanilla's own hand comes last. */
    void hands() {
        this.run("tp @a 320.5 -60 0.5");
        this.context.waitTicks(20);
        this.run("fill 316 -60 5 325 -57 5 oak_planks");
        this.run("setblock 322 -60 3 campfire");

        this.handShots(MORNING, "morning");
        // The glass still reflects the sky with diffuse GI off. The hand takes only direct light.
        this.hold("glass", "diamond_sword");
        this.configure(config -> config.diffuseGi = false);
        this.context.waitTicks(20);
        this.screenshot("hands_reflections_without_diffuse_gi");
        this.configure(config -> config.diffuseGi = true);
        this.handShots(NIGHT, "night");
        this.configure(config -> config.tracedHands = false);
        this.screenshot("hands_vanilla");
        this.configure(config -> config.tracedHands = true);
        this.hold("air", "air");
    }

    private void handShots(int time, String name) {
        this.goTo(time, "320.5 -59 0.5 0 15", 60);
        this.hold("air", "shield");
        this.screenshot("hands_" + name + "_empty");
        this.hold("red_stained_glass", "diamond_sword[enchantment_glint_override=true]");
        this.screenshot("hands_" + name + "_glass_and_glint");
        this.hold("filled_map[map_id=0]", "air");
        this.screenshot("hands_" + name + "_map");
        this.hold("torch", "stone");
        this.screenshot("hands_" + name + "_torch");
    }

    private void hold(String mainHand, String offHand) {
        this.run("item replace entity @a weapon.mainhand with " + mainHand);
        this.run("item replace entity @a weapon.offhand with " + offHand);
        this.context.waitTicks(20);
    }

    /** The same hall with everything moving, then broken lights, a light in the hand, and the open night. */
    void lightMotion() {
        this.run("tag @e[type=cow,x=199,y=-60,z=6,distance=..3] add hall_walker");
        this.goTo(NOON, "198.5 -59 -5.5 0 12", 30);
        this.context.getInput().holdKey(options -> options.keyLeft);
        for (int tick = 0; tick < 12; tick++) {
            this.run("execute as @e[tag=hall_walker] at @s run tp @s ~0.15 ~ ~");
            this.context.waitTick();
        }
        this.context.runOnClient(client -> client.player.turn(20, 4));
        this.screenshot("lights_moving");
        this.configure(config -> config.debugView = DebugView.DIFFUSE_GI);
        this.screenshot("lights_moving_diffuse_gi");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.context.getInput().releaseKey(options -> options.keyLeft);

        // Their sections change to the same mesh or none at all.
        this.run("setblock 194 -60 5 air");
        this.run("setblock 199 -60 9 air");
        this.run("setblock 207 -55 2 air");
        this.run("setblock 208 -60 8 air");
        this.run("setblock 202 -60 1 air");
        this.run("setblock 190 -58 9 air");
        this.run("setblock 193 -60 12 air");
        this.run("setblock 197 -60 13 air");
        this.run("setblock 210 -60 12 air");
        this.run("fill 201 -61 11 206 -61 13 smooth_stone");
        this.goTo(NOON, "200.5 -59 -2.5 0 12", 40);
        this.screenshot("lights_broken");
        this.run("item replace entity @a weapon.mainhand with minecraft:torch");
        this.context.waitTicks(20);
        this.screenshot("lights_held_torch");
        this.run("item replace entity @a weapon.mainhand with minecraft:soul_lantern");
        this.context.waitTicks(20);
        this.screenshot("lights_held_soul_lantern");
        this.run("item replace entity @a weapon.mainhand with air");

        this.run("tp @a 240.5 -60 0.5");
        this.context.waitTicks(20);
        this.run("fill 236 -60 8 245 -57 8 oak_planks");
        this.run("fill 236 -56 4 245 -56 8 oak_slab");
        this.run("setblock 240 -60 5 campfire");
        this.run("setblock 237 -57 7 lantern[hanging=true]");
        this.run("setblock 244 -57 7 soul_lantern[hanging=true]");
        this.run("place feature minecraft:oak 248 -60 4");
        this.run("summon villager 242.5 -60 4.5 {NoAI:1b,Rotation:[150f,0f]}");
        this.goTo(NIGHT, "240.5 -59 -2.5 0 8", 60);
        this.screenshot("lights_night_camp");
        this.goTo(MORNING, "240.5 -59 -2.5 0 8", 60);
        this.screenshot("lights_morning_camp");
        this.configure(config -> config.defaultRoughness = 0.15f);
        this.screenshot("lights_morning_camp_glossy");
        this.configure(config -> config.defaultRoughness = new SunflowerConfig().defaultRoughness);
    }
}
