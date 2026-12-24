package com.synsenetwork.sunflower.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.entity.LightningBolt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.stream.StreamSupport;

/** A thunderstorm next to plain rain, and lightning at night. */
final class ThunderstormScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Of 255, for the whole picture. */
    private static final double MIN_DARKENING = 15;
    private static final double MIN_FLASH = 15;
    private static final double MAX_AFTERGLOW = 3;
    /** Of a flash, which lasts about 150 milliseconds. */
    private static final int FLASH_FRAMES = 10;
    private static final int MAX_STRIKE_TICKS = 40;
    private static final int AFTERGLOW_TICKS = 40;

    ThunderstormScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void thunderstorm() {
        String overForest = "14.823 87 58.499 -72.3 10";
        this.run("gamemode spectator @a");
        this.toggleHud();

        this.setWeather(Weather.RAIN);
        this.goTo(NOON, overForest);
        BufferedImage rain = this.picture("thunderstorm_only_rain");
        this.setWeather(Weather.THUNDER);
        this.goTo(NOON, overForest);
        BufferedImage storm = this.picture("thunderstorm_day");
        this.check("A thunderstorm is darker than rain", this.brighter(rain, storm), MIN_DARKENING);
        this.configure(config -> config.thunderstorms = false);
        BufferedImage usual = this.picture("thunderstorm_off");
        this.check("The setting makes it darker", this.brighter(usual, storm), MIN_DARKENING);
        this.configure(config -> config.thunderstorms = true);

        this.goTo(NIGHT, overForest);
        BufferedImage night = this.picture("thunderstorm_night");
        this.strike("80 70 80");
        BufferedImage flash = this.picture(this.screenshotNow("thunderstorm_lightning"));
        this.check("Lightning lights up the night", this.brighter(flash, night), MIN_FLASH);
        this.context.waitTicks(AFTERGLOW_TICKS);
        BufferedImage after = this.picture(this.screenshotNow("thunderstorm_after_lightning"));
        this.check("Nothing is left of it", -Math.abs(this.brighter(after, night)), -MAX_AFTERGLOW);

        this.goTo(NIGHT, "40 72 60 -60 20");
        this.screenshot("thunderstorm_ground");
        this.strike("60 70 50");
        this.screenshotNow("thunderstorm_ground_lightning");

        this.setWeather(Weather.CLEAR);
        this.toggleHud();
    }

    /** Lets lightning strike, and draws some frames of the flash. */
    private void strike(String position) {
        this.run("summon lightning_bolt " + position);
        this.context.waitFor(client -> StreamSupport.stream(client.level.entitiesForRendering().spliterator(), false)
                .anyMatch(LightningBolt.class::isInstance), MAX_STRIKE_TICKS);
        this.context.waitTick();
        this.context.runOnClient(client -> {
            for (int frame = 0; frame < FLASH_FRAMES; frame++) {
                client.renderFrame(true);
            }
        });
    }

    private double brighter(BufferedImage first, BufferedImage second) {
        return this.difference(first, second, REFERENCE_BLOCK_PIXELS).brighter();
    }

    private void check(String what, double value, double min) {
        LOGGER.info("{}: {} of 255", what, value);
        if (value < min) {
            throw new AssertionError(what + ": " + value + " of 255 is less than " + min);
        }
    }
}
