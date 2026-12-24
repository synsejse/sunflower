package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.DebugView;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.renderer.EndFlashState;

/** The Nether and the End. */
final class DimensionScenes extends SceneGroup {
    /** Of 255, for bare stone without any lamp. */
    private static final double MIN_CAVE_BRIGHTNESS = 20;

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
}
