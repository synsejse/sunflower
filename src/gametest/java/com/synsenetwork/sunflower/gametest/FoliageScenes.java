package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** Plants and leaves. */
final class FoliageScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final double PIG_BLOCKS_PER_TICK = 0.2;
    /** About one plant. */
    private static final int BLOCK_PIXELS = 40;
    /** Of 255, by how much bent plants change the meadow at least, and everything else at most. */
    private static final double MIN_CHANGE = 3;
    /** Of 255, by how much the light on a small part of a sapling may change as it bends in the wind. */
    private static final double MAX_WIND_CHANGE = 22;
    private static final int SAPLING_PIXELS = 24;

    FoliageScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Trees with the sun behind them, below them and above. */
    void foliageForest() {
        this.run("gamemode spectator @a");
        this.toggleHud();

        this.goTo(EARLY_MORNING, "62 78 40 -97 -4");
        this.screenshot("foliage_forest_backlit");
        this.configure(config -> config.foliageSubsurface = false);
        this.screenshot("foliage_forest_backlit_solid");
        this.configure(config -> config.foliageSubsurface = true);

        this.goTo(GOLDEN_HOUR - 250, "120 95 40 83 4");
        this.screenshot("foliage_forest_evening");
        this.goTo(NOON, "62 78 40 -97 -35");
        this.screenshot("foliage_forest_canopy");
        this.toggleHud();
    }

    /** Steps of grass blocks. The green edge has to lie on top of the dirt on all of their sides, near and far. */
    void grassSides() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("992 -57 94 -70 5");
        for (int step = 0; step < 8; step++) {
            this.run("fill %d %d 92 %d %d 108 grass_block".formatted(1000 + step, step - 60, 1000 + step, step - 60));
        }

        this.run("time set " + MORNING);
        this.screenshot("foliage_grass_sides");
        this.configure(config -> config.debugView = DebugView.ALBEDO);
        this.screenshot("foliage_grass_sides_albedo");
        this.goTo(MORNING, "930 -50 100 -90 4");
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
        this.visit("992.5 -60 0.5");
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

        this.goTo(EARLY_MORNING, "993.5 -59.5 0.5 -90 4");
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

        this.goTo(EARLY_MORNING, "1013.5 -59 0.5 90 10");
        this.screenshot("foliage_front_lit");
        this.goTo(NOON, "993.5 -57 0.5 -90 25");
        this.screenshot("foliage_noon");
        // The sun only grazes this side of the crown. The shadows on it have to move with the leaves, not come and go.
        this.run("fill 1024 -57 -2 1028 -56 2 oak_leaves[persistent=true]");
        this.run("fill 1025 -55 -1 1027 -54 1 oak_leaves[persistent=true]");
        this.goTo(NOON, "1033 -57 0.5 90 0");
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

        this.goTo(DUSK + 1000, "993.5 -59.5 0.5 -90 -4");
        this.screenshot("foliage_moonlit");
        this.run("setblock 997 -60 0 torch");
        this.goTo(NIGHT, "993.5 -59 0.5 -90 15");
        this.screenshot("foliage_torch");

        // Broken and planted blocks replace the moving geometry of a section.
        this.run("setblock 997 -60 0 air");
        this.run("fill 995 -60 -4 997 -60 4 allium");
        this.goTo(MORNING, "993.5 -59 0.5 -90 15");
        this.screenshot("foliage_replanted");

        this.run("fill 994 -60 14 1002 -56 22 oak_planks hollow");
        this.run("fill 995 -61 15 1001 -61 21 grass_block");
        this.run("fill 995 -60 15 1001 -60 21 short_grass");
        this.run("setblock 998 -57 18 lantern[hanging=true]");
        this.goTo(MORNING, "995.5 -59.5 15.5 -45 10");
        this.configure(config -> config.debugView = DebugView.MOTION_VECTORS);
        this.screenshot("foliage_indoors_mv");
        this.configure(config -> config.debugView = DebugView.NONE);
        this.screenshot("foliage_indoors");

        this.toggleHud();
    }

    /**
     * A pig walks through a meadow, whose far end lies under a roof where no wind reaches. Plants bend aside for it on
     * all of its way, and stand as before once it is gone.
     */
    void meadowPath() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("1822 -56 0");
        this.run("fill 1824 -60 -10 1836 -60 10 short_grass");
        this.run("fill 1829 -60 -10 1829 -60 10 poppy");
        for (int z = -9; z <= 9; z += 3) {
            this.run("setblock 1828 -60 " + z + " tall_grass[half=lower]");
            this.run("setblock 1828 -59 " + z + " tall_grass[half=upper]");
        }
        this.run("fill 1822 -54 4 1838 -54 12 stone");
        this.configure(config -> config.wavingFoliage = false);

        this.goTo(MORNING, "1823.5 -57.5 0 -90 32");
        BufferedImage calm = this.picture("foliage_meadow");
        this.run("summon pig 1828.5 -60 -10 {NoAI:1b,Rotation:[0f,0f]}");
        this.walkPig(-8, 0);
        this.checkBending(calm, this.picture(this.screenshotNow("foliage_meadow_pig")), true);
        this.configure(config -> config.debugView = DebugView.MOTION_REPROJECTION);
        this.walkPig(-8, 0);
        this.screenshotNow("foliage_meadow_pig_reprojection");
        this.configure(config -> config.debugView = DebugView.NONE);

        this.goTo(MORNING, "1823.5 -57.5 6.5 -90 32");
        this.settle();
        this.walkPig(2, 7);
        this.screenshotNow("foliage_meadow_pig_under_roof");

        this.run("kill @e[type=pig]");
        this.goTo(MORNING, "1823.5 -57.5 0 -90 32");
        this.checkBending(calm, this.picture("foliage_meadow_after"), false);

        this.configure(config -> config.wavingFoliage = true);
        this.toggleHud();
    }

    /**
     * Saplings in the wind, whose texture is closer to one edge of their block than to the other. Both sides of a plant
     * have to bend alike all the same, or one of them keeps all light from parts of the other, which come and go.
     */
    void saplingsInWind() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.visit("1864 -56 0");
        this.run("fill 1866 -60 -3 1868 -60 3 cherry_sapling");
        this.configure(config -> {
            config.wavingFoliage = false;
            config.debugView = DebugView.DIFFUSE_GI;
        });
        this.goTo(MORNING, "1864.5 -58.5 0.5 -90 35");
        BufferedImage calm = this.picture("foliage_saplings_calm");

        this.configure(config -> config.wavingFoliage = true);
        this.settle();
        double largest = 0;
        for (int step = 0; step < 8; step++) {
            this.context.waitTicks(8);
            BufferedImage picture = this.picture(this.screenshotNow("foliage_saplings_wind_" + step));
            largest = Math.max(largest, this.difference(calm, picture, SAPLING_PIXELS).largest());
        }
        LOGGER.info("Wind changes the light on saplings by up to {} of 255", largest);
        if (largest > MAX_WIND_CHANGE) {
            throw new AssertionError("The sides of a sapling shade each other: " + largest);
        }

        this.configure(config -> config.debugView = DebugView.NONE);
        this.toggleHud();
    }

    private void walkPig(double startZ, double endZ) {
        for (double z = startZ; z <= endZ; z += PIG_BLOCKS_PER_TICK) {
            this.run(String.format(Locale.ROOT, "tp @e[type=pig] 1828.5 -60 %.2f", z));
            this.context.waitTick();
        }
    }

    /** Holds the place that the pig has just left against the meadow without it. */
    private void checkBending(BufferedImage calm, BufferedImage picture, boolean bends) {
        int left = calm.getWidth() * 30 / 100;
        int top = calm.getHeight() * 35 / 100;
        int width = calm.getWidth() * 12 / 100;
        int height = calm.getHeight() * 25 / 100;
        Difference change = this.difference(picture.getSubimage(left, top, width, height),
                calm.getSubimage(left, top, width, height), BLOCK_PIXELS);
        LOGGER.info("Where a pig has walked, the meadow differs by {} of 255", change.absolute());
        if (bends != change.absolute() > MIN_CHANGE) {
            throw new AssertionError((bends ? "No plant bends: " : "Plants stay bent: ") + change);
        }
    }
}
