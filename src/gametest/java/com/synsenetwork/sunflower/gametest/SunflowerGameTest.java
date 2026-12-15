package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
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

        context.runOnClient(client -> SunflowerConfig.get().sunShadows = false);
        context.waitTicks(5);
        this.screenshot(context, "yard_no_shadows");
        context.runOnClient(client -> SunflowerConfig.get().sunShadows = true);
        context.waitTicks(5);

        context.runOnClient(client -> client.gui.setScreen(new VideoSettingsScreen(null, client, client.options)));
        context.waitTicks(5);
        this.screenshot(context, "video_settings");

        context.runOnClient(client -> client.gui.setScreen(SunflowerConfigScreen.create(null)));
        context.waitTicks(5);
        this.screenshot(context, "sunflower_settings");

        context.runOnClient(client -> client.gui.setScreen(null));
        context.waitTicks(5);

        this.goTo(context, world, NOON + 1500, "5.5 -60 4.5 10 45", 40);
        this.screenshot(context, "leaf_shadows");
        this.goTo(context, world, NIGHT, "1.5 -60 0.5 0 12", 40);
        this.screenshot(context, "yard_night");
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
