package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.awt.image.BufferedImage;
import java.util.List;

/** What blocks, items and mobs are made of, and how they get wet. */
final class MaterialScenes extends SceneGroup {
    private static final int RED_SHIFT = 16;
    private static final int EYE_PIXELS = 40;
    private static final double MIN_EYE_RED = 100;

    MaterialScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Shelves of metals, gems, ice, polished stone, ores and things that glow in part, by day and by night. */
    void materials() {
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
                        + "furnace[lit=true,facing=north] redstone_lamp[lit=true] sculk_catalyst "
                        + "respawn_anchor[charges=4]");
        int left = 825;
        int front = 4;

        this.run("gamemode creative @a");
        this.visit("820.5 -58 -3.5");
        for (int shelf = 0; shelf < shelves.size(); shelf++) {
            String[] blocks = shelves.get(shelf).split(" ");
            int y = -60 + shelf;
            int z = front + shelf;
            for (int i = 0; i < blocks.length; i++) {
                int x = left - i;
                if (shelf > 0) {
                    this.run("fill " + x + " -60 " + z + " " + x + " " + (y - 1) + " " + z + " smooth_stone");
                }
                this.run("setblock " + x + " " + y + " " + z + " " + blocks[i]);
            }
        }

        this.run("setblock 814 -60 3 amethyst_cluster[facing=up]");
        this.run("setblock 813 -60 3 brewing_stand");
        this.run("fill 810 -60 4 812 -58 4 stone");
        this.run("fill 810 -60 3 812 -58 3 glow_lichen[south=true]");
        this.run("summon armor_stand 828.5 -60 3.5 {Rotation:[180f,0f],equipment:{"
                + "head:{id:\"minecraft:golden_helmet\"},chest:{id:\"minecraft:diamond_chestplate\"},"
                + "legs:{id:\"minecraft:iron_leggings\"},feet:{id:\"minecraft:netherite_boots\"}}}");
        this.run("summon iron_golem 831.5 -60 4.5 {NoAI:1b,Rotation:[170f,0f]}");
        this.run("summon enderman 834.5 -60 4.5 {NoAI:1b,Rotation:[170f,0f]}");
        this.run("summon item 827 -60 1.5 {Item:{id:\"minecraft:gold_ingot\"},Motion:[0d,0d,0d],"
                + "PickupDelay:32767s}");
        this.run("item replace entity @a weapon.mainhand with minecraft:diamond_sword");

        this.goTo(MORNING, "820.5 -58 -3.5 0 5");
        this.screenshot("materials_morning");
        this.configure(config -> config.debugView = DebugView.SPECULAR_GI);
        this.screenshot("materials_morning_reflections");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.textureRelief = true;
        });
        this.screenshot("materials_morning_relief");
        this.configure(config -> {
            config.textureRelief = false;
            config.integratedPbr = false;
        });
        this.screenshot("materials_morning_no_pbr");
        this.configure(config -> config.integratedPbr = true);

        this.goTo(NIGHT, "820.5 -58 -3.5 0 5");
        this.screenshot("materials_night");
        this.configure(config -> config.glowingOres = false);
        this.screenshot("materials_night_no_glowing_ores");
        this.configure(config -> config.glowingOres = true);

        this.goTo(NIGHT, "812.5 -60 -0.5 0 10");
        this.screenshot("materials_night_lichen");
        this.goTo(MORNING, "831.5 -60 -0.5 0 5");
        this.screenshot("materials_entities");
    }

    /** An eyeblossom in a dark room, whose model lights up its eye. It gives off no light that any block would know of. */
    void litByModel() {
        this.visit("845.5 -59 -18 180 0");
        this.run("fill 841 -61 -25 850 -55 -16 black_concrete hollow");
        this.run("setblock 845 -61 -20 grass_block");
        this.run("setblock 845 -60 -20 open_eyeblossom");

        // Vanilla moves flowers a little out of the middle of their blocks.
        this.goTo(NIGHT, "845.5 -60 -17.9 186 27.5");
        this.configure(config -> config.integratedPbr = false);
        BufferedImage picture = this.picture("lit_by_model");
        this.configure(config -> config.integratedPbr = true);

        int left = (picture.getWidth() - EYE_PIXELS) / 2;
        int top = (picture.getHeight() - EYE_PIXELS) / 2;
        double red = this.blockMean(picture, left, top, RED_SHIFT, EYE_PIXELS);
        if (red < MIN_EYE_RED) {
            throw new AssertionError("An eye that its model lights up only has a red of " + red);
        }
    }

    /** A paved yard in the rain: open in the middle, with a stone roof on one side and a glass one on the other. */
    void puddles() {
        this.visit("860.5 -58 -4.5");
        this.run("fill 848 -61 0 872 -61 16 stone");
        this.run("fill 858 -61 0 862 -61 16 stone_bricks");
        this.run("fill 848 -56 2 853 -56 14 stone");
        this.run("fill 867 -56 2 872 -56 14 glass");
        this.run("fill 855 -60 14 865 -57 14 red_concrete");
        this.run("fill 857 -60 12 857 -59 12 gold_block");
        this.run("setblock 863 -60 11 sea_lantern");

        this.goTo(MORNING, "860.5 -57 -4.5 0 18");
        this.screenshot("puddles_dry");

        this.setWeather(Weather.RAIN);
        this.goTo(MORNING, "860.5 -57 -4.5 0 18");
        this.screenshot("puddles_rain");
        this.goTo(MORNING, "860.5 -60 2.5 0 45");
        this.screenshot("puddles_rain_closeup");
        this.goTo(MORNING, "855.5 -59 4.5 60 30");
        this.screenshot("puddles_stone_roof");
        this.goTo(MORNING, "865.5 -59 4.5 -60 30");
        this.screenshot("puddles_glass_roof");
        this.goTo(NIGHT, "860.5 -57 -4.5 0 18");
        this.screenshot("puddles_rain_night");

        this.configure(config -> config.rainPuddles = false);
        this.screenshot("puddles_rain_night_off");
        this.configure(config -> config.rainPuddles = true);

        // The ground is still wet after the rain, unless the history of the world starts over.
        this.setWeather(Weather.CLEAR);
        this.goTo(GOLDEN_HOUR, "860.5 -57 -4.5 0 18");
        this.context.waitTicks(40);
        this.screenshotNow("puddles_after_rain");
    }
}
