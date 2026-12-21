package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

import java.util.Locale;

/** Plants and leaves. */
final class FoliageScenes extends SceneGroup {
    FoliageScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Trees with the sun behind them, below them and above. */
    void foliageForest() {
        this.run("gamemode spectator @a");
        this.toggleHud();

        this.goTo(EARLY_MORNING, "62 78 40 -97 -4", 400);
        this.screenshot("foliage_forest_backlit");
        this.configure(config -> config.foliageSubsurface = false);
        this.screenshot("foliage_forest_backlit_solid");
        this.configure(config -> config.foliageSubsurface = true);

        this.goTo(GOLDEN_HOUR - 250, "120 95 40 83 4", 100);
        this.screenshot("foliage_forest_evening");
        this.goTo(NOON, "62 78 40 -97 -35", 60);
        this.screenshot("foliage_forest_canopy");
        this.toggleHud();
    }

    /** Steps of grass blocks. The green edge has to lie on top of the dirt on all of their sides, near and far. */
    void grassSides() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        // The previous scene can be too far away for the server to accept the fill commands.
        this.goTo(MORNING, "992 -57 94 -70 5", 40);
        for (int step = 0; step < 8; step++) {
            this.run("fill %d %d 92 %d %d 108 grass_block".formatted(1000 + step, step - 60, 1000 + step, step - 60));
        }

        this.context.waitTicks(40);
        this.context.runOnClient(client -> {
            for (int step = 0; step < 8; step++) {
                BlockPos middle = new BlockPos(1000 + step, step - 60, 100);
                if (!client.level.getBlockState(middle).is(Blocks.GRASS_BLOCK)) {
                    throw new AssertionError("Missing grass step at " + middle);
                }
            }
        });
        this.screenshot("foliage_grass_sides");
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        this.screenshot("foliage_grass_sides_albedo");
        this.goTo(MORNING, "930 -50 100 -90 4", 20);
        this.screenshot("foliage_grass_sides_far_albedo");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.toggleHud();
    }

    /**
     * One of each kind of foliage in a meadow with the sun behind it, then in front of it, above and as the moon, and
     * how it moves in the wind. Only the plants in the hut have to stay still.
     */
    void foliageField() {
        this.run("gamemode creative @a");
        this.run("tp @a 992.5 -60 0.5");
        this.context.waitTicks(20);
        this.run("fill 994 -60 -9 1012 -60 9 short_grass");
        for (int z = -8; z <= 8; z += 4) {
            this.run("setblock 1003 -60 " + z + " tall_grass[half=lower]");
            this.run("setblock 1003 -59 " + z + " tall_grass[half=upper]");
            this.run("setblock 1005 -60 " + z + " sunflower[half=lower]");
            this.run("setblock 1005 -59 " + z + " sunflower[half=upper]");
        }
        this.run("fill 996 -60 -3 996 -60 -1 poppy");
        this.run("fill 996 -60 2 996 -60 3 cornflower");
        this.run("setblock 998 -60 0 oak_sapling");
        this.run("setblock 998 -60 4 fern");
        this.run("setblock 997 -60 -5 potted_dandelion");
        this.run("setblock 999 -60 -5 firefly_bush");
        this.run("fill 999 -61 5 1001 -61 8 farmland[moisture=7]");
        this.run("fill 999 -60 5 1001 -60 8 wheat[age=7]");
        this.run("fill 1008 -60 -8 1008 -57 -5 stone");
        this.run("fill 1007 -60 -8 1007 -57 -5 vine[east=true]");
        this.run("fill 1009 -60 3 1009 -58 5 oak_leaves[persistent=true]");
        this.run("fill 1009 -60 -1 1009 -58 1 cherry_leaves[persistent=true]");
        this.run("place feature minecraft:oak 1014 -60 -3");
        this.run("place feature minecraft:birch 1015 -60 5");
        this.toggleHud();

        this.goTo(EARLY_MORNING, "993.5 -59.5 0.5 -90 4", 80);
        this.screenshot("foliage_backlit");
        this.configure(config -> config.foliageSubsurface = false);
        this.screenshot("foliage_backlit_solid");
        this.configure(config -> config.foliageSubsurface = true);
        for (DebugView view : new DebugView[]{DebugView.ALBEDO, DebugView.NORMALS, DebugView.SUN_SHADOW}) {
            this.configure(config -> config.debugView = view);
            this.screenshot("foliage_debug_" + view.name().toLowerCase(Locale.ROOT));
        }
        this.configure(config -> config.debugView = DebugView.NONE);

        // Nothing but the wind moves here, so only foliage may show up. Without the noise of traced light, the
        // reprojection has to stay black but for the edges of texels and of shadows on the ground.
        this.configure(config -> config.debugView = DebugView.MOTION_VECTORS);
        this.screenshot("foliage_wind_mv");
        this.configure(config -> {
            config.debugView = DebugView.MOTION_REPROJECTION;
            config.diffuseGi = false;
            config.specularReflections = false;
            config.emissiveLights = false;
            config.volumetricLight = false;
        });
        this.screenshot("foliage_wind_reprojection");
        this.configure(config -> {
            config.diffuseGi = true;
            config.specularReflections = true;
            config.emissiveLights = true;
            config.volumetricLight = true;
            config.wavingFoliage = false;
            config.wavingLeaves = false;
            config.debugView = DebugView.MOTION_VECTORS;
        });
        this.screenshot("foliage_calm_mv");
        this.configure(config -> {
            config.wavingFoliage = true;
            config.wavingLeaves = true;
            config.debugView = DebugView.NONE;
        });
        for (int step = 0; step < 4; step++) {
            this.context.waitTicks(10);
            this.screenshot("foliage_wind_" + step);
        }
        // No plant may darken from its middle outwards as it bends.
        this.configure(config -> config.debugView = DebugView.DIFFUSE_GI);
        for (int step = 0; step < 4; step++) {
            this.context.waitTicks(10);
            this.screenshot("foliage_wind_gi_" + step);
        }
        this.configure(config -> config.debugView = DebugView.NONE);

        this.goTo(EARLY_MORNING, "1013.5 -59 0.5 90 10", 40);
        this.screenshot("foliage_front_lit");
        this.goTo(NOON, "993.5 -57 0.5 -90 25", 40);
        this.screenshot("foliage_noon");
        // The sun only grazes this side of the crown. The shadows on it have to move with the leaves, not come and go.
        this.run("fill 1024 -57 -2 1028 -56 2 oak_leaves[persistent=true]");
        this.run("fill 1025 -55 -1 1027 -54 1 oak_leaves[persistent=true]");
        this.goTo(NOON, "1033 -57 0.5 90 0", 40);
        this.configure(config -> config.debugView = DebugView.SUN_SHADOW);
        for (int step = 0; step < 3; step++) {
            this.context.waitTicks(10);
            this.screenshot("foliage_grazing_shadow_" + step);
        }
        // Every block of leaves has to keep its shade.
        this.configure(config -> {
            config.textureRelief = true;
            config.debugView = DebugView.ALBEDO;
        });
        for (int step = 0; step < 3; step++) {
            this.context.waitTicks(10);
            this.screenshot("foliage_wind_relief_" + step);
        }
        this.configure(config -> {
            config.textureRelief = false;
            config.debugView = DebugView.NONE;
        });

        this.goTo(DUSK + 1000, "993.5 -59.5 0.5 -90 -4", 40);
        this.screenshot("foliage_moonlit");
        this.run("setblock 997 -60 0 torch");
        this.goTo(NIGHT, "993.5 -59 0.5 -90 15", 40);
        this.screenshot("foliage_torch");

        // Broken and planted blocks replace the moving geometry of a section.
        this.run("setblock 997 -60 0 air");
        this.run("fill 995 -60 -4 997 -60 4 allium");
        this.goTo(MORNING, "993.5 -59 0.5 -90 15", 5);
        this.screenshot("foliage_replanted");

        this.run("fill 994 -60 14 1002 -56 22 oak_planks hollow");
        this.run("fill 995 -61 15 1001 -61 21 grass_block");
        this.run("fill 995 -60 15 1001 -60 21 short_grass");
        this.run("setblock 998 -57 18 lantern[hanging=true]");
        this.goTo(MORNING, "995.5 -59.5 15.5 -45 10", 40);
        this.configure(config -> config.debugView = DebugView.MOTION_VECTORS);
        this.screenshot("foliage_indoors_mv");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.screenshot("foliage_indoors");

        this.reloadShaders();
        this.goTo(MORNING, "993.5 -59.5 0.5 -90 4", 40);
        this.screenshot("foliage_reloaded");
        this.toggleHud();
    }
}
