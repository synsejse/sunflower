package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;

import java.nio.file.Path;

/** Renders a temporary world and saves screenshots to look at. Run it with -Psunflower.validation. */
public class SunflowerGameTest implements FabricClientGameTest {
    private static final Path SCREENSHOTS = Path.of(System.getProperty("sunflower.screenshotDir"));

    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            context.takeScreenshot(TestScreenshotOptions.of("world").withDestinationDir(SCREENSHOTS));
        }
    }
}
