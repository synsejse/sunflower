package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/** The forest at all times of day, and switching to vanilla and back. */
final class LandscapeScenes extends SceneGroup {
    LandscapeScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void landscape() {
        this.goTo(MORNING, "14.823 64 58.499 -72.3 4.2");
        this.screenshot("river_morning");

        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        this.context.waitTicks(5);
        this.screenshot("f3_debug");
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));

        this.goTo(MORNING, "14.823 64 58.499 -72.3 35");
        this.screenshot("outline");

        this.pressKey(InputConstants.KEY_F7);
        this.screenshot("outline_vanilla");
        this.pressKey(InputConstants.KEY_F7);
        this.pressKey(InputConstants.KEY_F10);
        this.screenshot("outline_toggled_back");

        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(MORNING, "14.823 87 58.499 -72.3 23");
        this.screenshot("forest_morning");
        this.shadowAndEdgeShots("forest_morning");
        this.goTo(NOON, "14.823 87 58.499 -72.3 23");
        this.screenshot("forest_noon");
        this.goTo(SUNSET, "14.823 110 58.499 90 5");
        this.screenshot("sunset");
        this.goTo(NIGHT, "14.823 87 58.499 -72.3 23");
        this.screenshot("forest_night");

        this.goTo(MORNING, "14.823 87 58.499 -72.3 23");
        this.screenshot("forest_resized", 1600, 900);
        this.toggleHud();
    }

    private void shadowAndEdgeShots(String name) {
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> config.softSunShadows = false);
        this.screenshot(name + "_sharp_shadows");
        this.configure(config -> {
            config.softSunShadows = true;
            config.sunDiameter = 5;
        });
        this.screenshot(name + "_wide_sun");
        this.configure(config -> {
            config.sunDiameter = defaults.sunDiameter;
            config.taa = false;
        });
        this.screenshot(name + "_fxaa_only");
        this.configure(config -> config.fxaa = false);
        this.screenshot(name + "_jagged");
        this.configure(config -> {
            config.taa = true;
            config.fxaa = true;
        });
    }
}
