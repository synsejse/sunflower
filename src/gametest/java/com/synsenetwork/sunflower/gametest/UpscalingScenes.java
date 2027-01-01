package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.config.UpscalerKind;
import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * Every upscaler that this machine runs, in front of a wall full of details. Standing still, its picture has to be that
 * of a long exposure, which it isn't with a jitter that goes the wrong way. While the camera moves, it has to be the
 * one that it makes of the same view standing still, which it isn't with motion of a wrong length or direction.
 */
final class UpscalingScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    /** Each pixel of a picture traced at half the width and height goes through 32 points, some of them twice. */
    private static final int HISTORY_TICKS = 80;
    private static final int FRAMES = 40;
    /** Four pixels of the picture. */
    private static final double BLOCKS_PER_FRAME = 0.1;
    /**
     * Of 255, how far a pixel may be off on average. FSR 3.1 and 4 stay below 4.6 and 3.1, and get to 8.1 with the
     * jitter turned round, and to 5.2 without motion.
     */
    private static final double MAX_STILL_ERROR = 6;
    /** A picture that is one pixel off gives at least 5.1. */
    private static final double MAX_MOVING_ERROR = 5;

    UpscalingScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void details() {
        this.buildDetailedWall();
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.configure(config -> config.eyeAdaptationStrength = 0);
        this.goTo(MORNING, WALL_VIEW.formatted(WALL_Z));
        BufferedImage truth = this.longExposure("upscaling_truth");
        BufferedImage traced = this.picture("upscaling_none");
        LOGGER.info("Without upscaling: {} off a long exposure", this.format(this.difference(traced, truth, 1)));

        for (UpscalerKind kind : UpscalerKind.values()) {
            String reason = this.context.computeOnClient(
                    client -> SunflowerRenderer.instance().picture.upscaler.whyNot(kind));
            if (reason != null) {
                LOGGER.info("{} doesn't run here: {}", kind, reason);
                continue;
            }
            for (UpscalingMode mode : new UpscalingMode[]{UpscalingMode.NATIVE, UpscalingMode.PERFORMANCE}) {
                this.compare(kind, mode, truth);
            }
        }

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.upscaler = defaults.upscaler;
            config.upscaling = defaults.upscaling;
            config.eyeAdaptationStrength = defaults.eyeAdaptationStrength;
        });
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private void compare(UpscalerKind kind, UpscalingMode mode, BufferedImage truth) {
        this.configure(config -> {
            config.upscaler = kind;
            config.upscaling = mode;
        });
        this.goTo(MORNING, WALL_VIEW.formatted(WALL_Z));
        this.settle();
        this.context.waitTicks(HISTORY_TICKS);
        if (this.context.computeOnClient(client -> SunflowerRenderer.instance().currentFrame().upscaler()) != kind) {
            throw new AssertionError(kind + " could be loaded but doesn't run");
        }

        String name = "upscaling_" + kind.name().toLowerCase(Locale.ROOT) + "_" + mode.name().toLowerCase(Locale.ROOT);
        Difference still = this.difference(this.picture(name), truth, 1);

        this.framesAlongWall(FRAMES - 1, BLOCKS_PER_FRAME);
        this.moveAlongWall(BLOCKS_PER_FRAME);
        BufferedImage moving = this.picture(this.screenshotNow(name + "_moving"));
        this.goTo(MORNING, WALL_VIEW.formatted(WALL_Z + FRAMES * BLOCKS_PER_FRAME));
        this.settle();
        this.context.waitTicks(HISTORY_TICKS);
        Difference moved = this.difference(moving, this.picture(name + "_moved"), 1);
        LOGGER.info("{} {}: {} off a long exposure, and {} off its own still picture while the camera moves", kind,
                mode, this.format(still), this.format(moved));
        if (still.absolute() > MAX_STILL_ERROR) {
            throw new AssertionError(kind + " " + mode + " makes another picture than a long exposure");
        }
        if (moved.absolute() > MAX_MOVING_ERROR) {
            throw new AssertionError(kind + " " + mode + " loses its picture while the camera moves");
        }
    }

    private String format(Difference difference) {
        return String.format(Locale.ROOT, "%.2f of 255 (%.2f brighter)", difference.absolute(), difference.brighter());
    }
}
