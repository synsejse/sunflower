package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.renderer.EndFlashState;
import net.minecraft.util.ARGB;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** The Nether and the End. */
final class DimensionScenes extends SceneGroup {
    /** Of 255, for bare stone without any lamp. */
    private static final double MIN_CAVE_BRIGHTNESS = 20;
    private static final int EDGE_PICTURES = 8;
    /** Of 255, for a pixel's green from one picture to the next. */
    private static final int MAX_EDGE_CHANGE = 8;
    private static final double MAX_FLICKERING_SHARE = 0.0002;
    /** Well beside the edge of the glass in {@link #checkGlass}. */
    private static final int COLUMNS_BESIDE_EDGE = 20;
    /** Of 255. */
    private static final int MIN_GLASS_CONTRAST = 15;
    /** By how much the wall of {@link TestSky} is more green than red at least. */
    private static final int MIN_GREEN = 40;
    /** Of 255, for how much more red water gets from the End's beams that it mirrors. It is 50. */
    private static final int MIN_MIRRORED_BEAMS = 25;
    /** The mirrored sky has wider pixels than the picture. */
    private static final int MAX_MIRRORED_OFFSET_COLUMNS = 6;
    private static final int MAX_EDGE_COLUMNS = 3;
    /** Of 255, for the green of glass behind thick fog. It is 6, and 70 with fog in the color of Sunflower's sky. */
    private static final int MAX_HIDDEN_CONTRAST = 30;

    DimensionScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    /** Their biomes with fog, storm and beams, then the Overworld, whose scene must be whole. */
    void otherDimensions(boolean showsNether, boolean showsEnd) {
        this.run("gamemode spectator @a");
        this.toggleHud();
        if (showsNether) {
            this.nether();
        }
        if (showsEnd) {
            this.end();
        }

        this.run("time set " + NOON);
        this.goToDimension("overworld", "14.823 87 58.499 -72.3 10");
        this.screenshot("overworld_again");
        this.toggleHud();
    }

    private void nether() {
        this.goToDimension("the_nether", "-96 94 -96 315 4");
        this.screenshot("nether_wastes");
        this.checkEdges();

        // The storm keeps its output while the grid and its history go away with the colored fog.
        long full = this.stats().targetBytes();
        this.configure(config -> config.coloredLightFog = false);
        this.screenshot("nether_wastes_storm");
        long storm = this.stats().targetBytes();
        if (storm >= full) {
            throw new AssertionError("Storm alone kept the air grid");
        }
        this.configure(config -> config.coloredLightFog = true);
        this.configure(config -> config.debugView = DebugView.VOLUMETRICS);
        this.screenshot("nether_wastes_debug");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.volumetricLight = false;
        });
        this.screenshot("nether_wastes_no_storm");
        this.configure(config -> {
            config.fog = false;
            config.coloredLightFog = false;
        });
        this.screenshot("nether_wastes_nothing");
        this.configure(config -> {
            config.volumetricLight = true;
            config.fog = true;
            config.coloredLightFog = true;
        });

        this.goToDimension("the_nether", "-8 37 40 225 4");
        this.screenshot("nether_soul_sand_valley");
        this.goToDimension("the_nether", "-8 60 40 225 4");
        this.screenshot("nether_soul_sand_valley_storm");
        this.goToDimension("the_nether", "-128 84 -56 0 8");
        this.screenshot("nether_basalt_deltas");
        this.goToDimension("the_nether", "-232 48 -320 135 8");
        this.screenshot("nether_warped_forest");
        this.goToDimension("the_nether", "240 38 -184 135 4");
        this.screenshot("nether_crimson_forest");
    }

    /** Distance brightens the bloom here, and is known for one point per pixel, which moves with the jitter. */
    private void checkEdges() {
        this.run("tick freeze");
        try {
            this.settle();
            long flickering = 0;
            BufferedImage previous = this.picture("nether_edges_0");
            for (int i = 1; i < EDGE_PICTURES; i++) {
                BufferedImage picture = this.picture("nether_edges_" + i);
                for (int y = 0; y < picture.getHeight(); y++) {
                    for (int x = 0; x < picture.getWidth(); x++) {
                        int change = ARGB.green(picture.getRGB(x, y)) - ARGB.green(previous.getRGB(x, y));
                        if (Math.abs(change) > MAX_EDGE_CHANGE) {
                            flickering++;
                        }
                    }
                }
                previous = picture;
            }

            double share = (double) flickering / ((EDGE_PICTURES - 1L) * previous.getWidth() * previous.getHeight());
            if (share > MAX_FLICKERING_SHARE) {
                throw new AssertionError(String.format(Locale.ROOT, "%.3f %% of the Nether flickers", share * 100));
            }
        } finally {
            this.run("tick unfreeze");
        }
    }

    private void end() {
        // Flashes come every 600 ticks, and none is near this time.
        this.run("time of the_end set " + NOON);
        this.goToDimension("the_end", "70 80 0 90 5");
        this.screenshot("end_shadows");
        this.goToDimension("the_end", "58 88 -58 45 12");
        this.screenshot("end_island");
        this.goToDimension("the_end", "0 75 60 180 -30");
        this.screenshot("end_stars");

        // Portals lead into a closed room in the stone.
        this.run("execute in the_end run fill 20 40 -2 24 42 2 air");
        this.goToDimension("the_end", "22.5 40 0.5 90 10");
        if (this.brightnessBelow(this.picture("end_cave")) < MIN_CAVE_BRIGHTNESS) {
            throw new AssertionError("The caves of the End are too dark to see anything");
        }

        this.goToDimension("the_end", "90 75 0 -60 -2");
        this.screenshot("end_void");
        this.configure(config -> config.debugView = DebugView.VOLUMETRICS);
        this.screenshot("end_void_debug");
        this.configure(config -> {
            config.debugView = DebugView.NONE;
            config.volumetricLight = false;
        });
        this.screenshot("end_void_no_beams");
        this.configure(config -> config.volumetricLight = true);

        this.checkGlass();
        this.checkModSky();

        // At its brightest about now.
        this.run("time of the_end set " + (NOON + 200));
        this.settle();
        String towardsFlash = this.context.computeOnClient(client -> {
            EndFlashState flash = client.level.endFlashState();
            if (flash.getIntensity(1) < 0.9F) {
                throw new AssertionError("The End's flash is only " + flash.getIntensity(1) + " bright");
            }
            return flash.getYAngle() + " " + flash.getXAngle();
        });
        this.goToDimension("the_end", "90 75 0 " + towardsFlash);
        this.screenshot("end_flash");
    }

    /** The beams are found at half resolution, and have to end where dark glass begins all the same. */
    private void checkGlass() {
        // Four panes end in the plane that the camera looks along, so all their edges meet in the middle column.
        for (int x = 100; x <= 106; x += 2) {
            this.run("execute in the_end run fill " + x + " 66 0 " + x + " 86 20 black_stained_glass");
        }
        this.goToDimension("the_end", "90 75 0.0 -90 0");
        BufferedImage picture = this.picture("end_glass");
        this.run("execute in the_end run fill 100 66 0 106 86 20 air");

        int row = picture.getHeight() / 2;
        int middle = picture.getWidth() / 2;
        int beams = ARGB.green(picture.getRGB(middle - COLUMNS_BESIDE_EDGE, row));
        int glass = ARGB.green(picture.getRGB(middle + COLUMNS_BESIDE_EDGE, row));
        if (beams - glass < MIN_GLASS_CONTRAST) {
            throw new AssertionError("The glass is as bright as the beams beside it: " + glass + " and " + beams);
        }

        int between = 0;
        for (int x = middle - COLUMNS_BESIDE_EDGE; x < middle + COLUMNS_BESIDE_EDGE; x++) {
            double share = (double) (ARGB.green(picture.getRGB(x, row)) - glass) / (beams - glass);
            if (share > 0.1 && share < 0.9) {
                between++;
            }
        }
        if (between > MAX_EDGE_COLUMNS) {
            throw new AssertionError("The edge of the glass is blurred over " + between + " columns");
        }
    }

    /** What a mod draws as the sky shows behind the world, and exactly where it would without ray tracing. */
    private void checkModSky() {
        // Too far away for the dragon's fog, which would cover the sky.
        this.goToDimension("the_end", "300 75 0.0 -90 0");
        this.context.runOnClient(client -> TestSky.show());
        BufferedImage picture = this.picture("end_mod_sky");
        int wallStart = this.firstGreenColumn(picture);
        if (Math.abs(wallStart - picture.getWidth() / 2) > 1) {
            throw new AssertionError("The mod's sky begins at column " + wallStart + " instead of in the middle");
        }
        this.checkGlassBeforeModSky();
        this.checkMirrors();

        this.configure(config -> config.modSkies = false);
        if (this.firstGreenColumn(this.picture("end_mod_sky_off")) < picture.getWidth()) {
            throw new AssertionError("The mod's sky shows although it is turned off");
        }

        this.configure(config -> config.modSkies = true);
        this.context.runOnClient(client -> TestSky.hide());
        if (this.firstGreenColumn(this.picture("end_own_sky")) < picture.getWidth()) {
            throw new AssertionError("The sky of a mod that draws none any more still shows");
        }
    }

    /** Glass just before the end of the loaded world fades into the mod's sky as everything else does. */
    private void checkGlassBeforeModSky() {
        this.run("execute in the_end run fill 470 150 60 470 182 100 black_stained_glass");
        BufferedImage picture = this.picture("end_mod_sky_glass");
        this.run("execute in the_end run fill 470 150 60 470 182 100 air");

        int row = picture.getHeight() / 8;
        int glass = ARGB.green(picture.getRGB(picture.getWidth() * 11 / 16, row));
        int sky = ARGB.green(picture.getRGB(picture.getWidth() * 13 / 16, row));
        if (Math.abs(glass - sky) > MAX_HIDDEN_CONTRAST) {
            throw new AssertionError("Fog shows glass before the mod's sky as " + glass + " instead of " + sky);
        }
    }

    /**
     * Still water mirrors the mod's sky just below where it is, and the beams before it. What stands at the end of the
     * loaded world fades into both.
     */
    private void checkMirrors() {
        this.run("execute in the_end run fill 300 72 -20 340 73 20 black_concrete");
        this.run("execute in the_end run fill 301 73 -19 339 73 19 water");
        this.run("execute in the_end run fill 484 90 60 484 130 100 black_concrete");
        this.goToDimension("the_end", "302 75 0.0 -90 10");
        this.configure(config -> config.waterWaves = false);
        BufferedImage picture = this.picture("end_mod_sky_mirrored");
        this.configure(config -> config.volumetricLight = false);
        BufferedImage withoutBeams = this.picture("end_mirrored_no_beams");
        this.configure(config -> {
            config.waterWaves = true;
            config.volumetricLight = true;
        });
        this.run("execute in the_end run fill 300 72 -20 340 73 20 air");
        this.run("execute in the_end run fill 484 90 60 484 130 100 air");
        this.goToDimension("the_end", "300 75 0.0 -90 0");

        int start = this.firstGreenColumn(picture, picture.getHeight() / 2);
        if (Math.abs(start - picture.getWidth() / 2) > MAX_MIRRORED_OFFSET_COLUMNS) {
            throw new AssertionError("The mirrored sky of a mod begins at column " + start);
        }
        int column = picture.getWidth() * 7 / 16;
        int row = picture.getHeight() / 2;
        int beams = ARGB.red(picture.getRGB(column, row)) - ARGB.red(withoutBeams.getRGB(column, row));
        if (beams < MIN_MIRRORED_BEAMS) {
            throw new AssertionError("The End's beams only add " + beams + " to the red of water");
        }

        int wall = ARGB.green(picture.getRGB(picture.getWidth() * 21 / 32, row));
        int sky = ARGB.green(picture.getRGB(picture.getWidth() * 23 / 32, row));
        if (Math.abs(wall - sky) > MAX_HIDDEN_CONTRAST) {
            throw new AssertionError("Fog mirrors a wall before the mod's sky as " + wall + " instead of " + sky);
        }
    }

    /** The same above the brightest part of the End's beams. */
    private int firstGreenColumn(BufferedImage picture) {
        return this.firstGreenColumn(picture, picture.getHeight() / 8);
    }

    /** The first column of the row that is much more green than red, or the picture's width. */
    private int firstGreenColumn(BufferedImage picture, int row) {
        for (int x = 0; x < picture.getWidth(); x++) {
            int color = picture.getRGB(x, row);
            if (ARGB.green(color) > ARGB.red(color) + MIN_GREEN) {
                return x;
            }
        }
        return picture.getWidth();
    }
}
