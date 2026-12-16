package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.CameraTurn;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

/** The frame warp: against the same view when it is really traced, at its edges, and fed by a mouse. */
final class WarpScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");

    private static final String PLACE = "14.823 87 58.499 ";
    /** Away from the river, whose textures move. */
    private static final float YAW = -25;
    private static final float PITCH = 23;
    private static final CameraTurn SMALL_TURN = new CameraTurn(5, -3);

    /** Of 255, how much dither can change a channel between two frames. */
    private static final int DITHER = 4;
    /** Seagrass and foam move between frames. If it blurred or shifted, it would be most of the picture. */
    private static final double MAX_CHANGED_SHARE = 0.03;
    /** Leaves are finer than a pixel, so that the turned picture can't match a traced one everywhere. */
    private static final double MIN_IMPROVEMENT = 4;
    private static final double MAX_ANGLE_ERROR = 1e-3;

    WarpScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void frameWarp() {
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.goTo(NOON, PLACE + YAW + " " + PITCH, 400);
        this.compareWithTracedViews();

        this.run("gamemode creative @a");
        this.toggleHud();
        this.goTo(MORNING, "14.823 64 58.499 -72.3 35", 100);
        this.showEdges();
        this.followMouse();
        this.toggleByKey();
    }

    /** Without anything that is noisy or moves, frames only differ by where they are seen from. */
    private void compareWithTracedViews() {
        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.diffuseGi = false;
            config.specularReflections = false;
            config.emissiveLights = false;
            config.volumetricLight = false;
            config.coloredLightFog = false;
            config.clouds = false;
            config.waterWaves = false;
            config.waterCaustics = false;
            config.wavingFoliage = false;
            config.wavingLeaves = false;
            config.vignette = false;
            config.frameWarp = false;
        });
        BufferedImage traced = this.picture("warp_traced");
        BufferedImage again = this.picture("warp_traced_again");

        this.configure(config -> config.frameWarp = true);
        this.turnBy(CameraTurn.NONE);
        BufferedImage unturned = this.picture("warp_turned_by_nothing");
        this.turnBy(SMALL_TURN);
        BufferedImage turned = this.picture("warp_turned");
        this.turnBy(null);

        this.configure(config -> config.frameWarp = false);
        this.goTo(NOON, PLACE + (YAW + SMALL_TURN.yawDegrees()) + " " + (PITCH + SMALL_TURN.pitchDegrees()), 20);
        BufferedImage truth = this.picture("warp_truth");

        double changed = this.changedShare(traced, unturned);
        double turnedError = this.difference(truth, turned);
        double tracedError = this.difference(truth, traced);
        LOGGER.info("Frame warp: {} of the pixels change between two frames, {} if one is turned by nothing",
                this.changedShare(traced, again), changed);
        LOGGER.info("Frame warp: the turned picture is off by {} from a traced one, the original by {}",
                turnedError, tracedError);
        this.check(changed < MAX_CHANGED_SHARE, "A turn by nothing changes pixels");
        this.check(turnedError * MIN_IMPROVEMENT < tracedError, "The turned picture is misplaced");

        this.configure(config -> {
            config.diffuseGi = defaults.diffuseGi;
            config.specularReflections = defaults.specularReflections;
            config.emissiveLights = defaults.emissiveLights;
            config.volumetricLight = defaults.volumetricLight;
            config.coloredLightFog = defaults.coloredLightFog;
            config.clouds = defaults.clouds;
            config.waterWaves = defaults.waterWaves;
            config.waterCaustics = defaults.waterCaustics;
            config.wavingFoliage = defaults.wavingFoliage;
            config.wavingLeaves = defaults.wavingLeaves;
            config.vignette = defaults.vignette;
            config.frameWarp = true;
        });
    }

    /** With vanilla's block outline, the hand and the HUD, which have to stay on the block and on the screen. */
    private void showEdges() {
        this.screenshot("warp_outline_traced");
        this.turnBy(new CameraTurn(12, -8));
        this.screenshot("warp_outline_turned");
        this.configure(config -> config.frameWarpDebug = true);
        this.screenshot("warp_outline_turned_tinted");

        // Sunflower draws this one itself.
        this.configure(config -> {
            config.frameWarpDebug = false;
            config.selectionOutline = SelectionOutlineStyle.RAINBOW;
        });
        this.screenshot("warp_rainbow_outline_turned");
        this.configure(config -> {
            config.frameWarpDebug = true;
            config.selectionOutline = SelectionOutlineStyle.DEFAULT;
        });

        // As if the player first looks to the right and then back left, past where the last frame was seen from.
        this.turnBy(new CameraTurn(-16, 0));
        this.lookRight(10);
        this.screenshot("warp_back_tinted");
        this.configure(config -> config.frameWarpDebug = false);
        this.lookRight(-10);
        this.context.waitTicks(5);
        this.lookRight(10);
        this.screenshot("warp_back");
        this.lookRight(-10);
        this.turnBy(null);
    }

    /** Between two frames, so that the next one to be traced has the last one as its history. */
    private void lookRight(float degrees) {
        this.context.runOnClient(client -> {
            client.player.setYRot(client.player.getYRot() + degrees);
            client.player.yRotO += degrees;
        });
    }

    /**
     * Moves the mouse while a frame is being traced, then lets vanilla have the same movement. Both have to turn the
     * camera by the same angles, up to straight down.
     */
    private void followMouse() {
        this.context.runOnClient(client -> {
            this.followMouse(client, 37, -12);
            this.followMouse(client, -80, 25);
            client.player.setXRot(85);
            this.followMouse(client, 10, 200);
        });
    }

    private void followMouse(Minecraft client, float x, float y) {
        long window = client.getWindow().handle();
        // It may ignore the first one.
        client.mouseHandler.onMove(window, 0, 0, 0, 0);
        client.mouseHandler.handleAccumulatedMovement();

        try (SDL_Event event = SDL_Event.calloc()) {
            for (int part = 0; part < 2; part++) {
                event.motion().type(SDLEvents.SDL_EVENT_MOUSE_MOTION)
                        .windowID(SDLVideo.SDL_GetWindowID(window))
                        .xrel(x / 2)
                        .yrel(y / 2);
                this.check(SDLEvents.SDL_PushEvent(event), "SDL doesn't take mouse events");
            }
        }
        client.gameRenderer.update(client.getDeltaTracker());
        client.gameRenderer.extract(client.getDeltaTracker(), true);
        client.gameRenderer.render();
        RenderSystem.getDevice().createCommandEncoder().submit();

        CameraTurn latched = SunflowerRenderer.instance().frameWarp().lastTurn();
        int left = SDLEvents.SDL_PeepEvents(null, SDLEvents.SDL_PEEKEVENT,
                SDLEvents.SDL_EVENT_MOUSE_MOTION, SDLEvents.SDL_EVENT_MOUSE_MOTION);
        this.check(left >= 2, "The frame warp took mouse movement away from vanilla");
        SDLEvents.SDL_FlushEvent(SDLEvents.SDL_EVENT_MOUSE_MOTION);

        float yaw = client.player.getYRot();
        float pitch = client.player.getXRot();
        client.mouseHandler.onMove(window, 0, 0, x, y);
        client.mouseHandler.handleAccumulatedMovement();
        yaw = client.player.getYRot() - yaw;
        pitch = client.player.getXRot() - pitch;

        LOGGER.info("Frame warp: the mouse turned the picture by {} and {}, then the player by {} and {}",
                latched.yawDegrees(), latched.pitchDegrees(), yaw, pitch);
        this.check(yaw != 0 && Math.abs(latched.yawDegrees() - yaw) < MAX_ANGLE_ERROR
                && Math.abs(latched.pitchDegrees() - pitch) < MAX_ANGLE_ERROR, "The frame warp foresaw another turn");
    }

    private void toggleByKey() {
        this.goTo(MORNING, "14.823 64 58.499 -72.3 4.2", 20);
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        this.context.waitTicks(20);
        this.screenshot("warp_f3");
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));

        this.context.getInput().pressKey(InputConstants.KEY_F8);
        this.context.waitTicks(5);
        this.check(!this.isOn(), "F8 doesn't switch the frame warp off");
        this.screenshot("warp_toggled_off");
        this.context.getInput().pressKey(InputConstants.KEY_F8);
        this.context.waitTicks(5);
        this.check(this.isOn(), "F8 doesn't switch the frame warp on again");
        this.reloadShaders();
        this.turnBy(SMALL_TURN);
        this.screenshot("warp_after_reload");
        this.context.takeScreenshot(TestScreenshotOptions.of("warp_resized").withDestinationDir(SCREENSHOTS)
                .withSize(1600, 900));
        this.turnBy(null);
    }

    private boolean isOn() {
        return this.context.computeOnClient(client -> SunflowerConfig.HANDLER.instance().frameWarp);
    }

    private void turnBy(@Nullable CameraTurn turn) {
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp().setTestTurn(turn));
        this.context.waitTicks(2);
    }

    private BufferedImage picture(String name) {
        Path file = this.context.takeScreenshot(TestScreenshotOptions.of(name).withDestinationDir(SCREENSHOTS));
        try {
            return ImageIO.read(file.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Of all color channels on average, out of 255, without the edges that had to be filled in. */
    private double difference(BufferedImage a, BufferedImage b) {
        int left = a.getWidth() / 5;
        int top = a.getHeight() / 5;
        long sum = 0;
        for (int y = top; y < a.getHeight() - top; y++) {
            for (int x = left; x < a.getWidth() - left; x++) {
                for (int shift = 0; shift < 24; shift += 8) {
                    sum += this.channelDifference(a.getRGB(x, y), b.getRGB(x, y), shift);
                }
            }
        }
        return sum / 3.0 / (a.getWidth() - 2 * left) / (a.getHeight() - 2 * top);
    }

    /** How many of all pixels differ by more than dither. */
    private double changedShare(BufferedImage a, BufferedImage b) {
        int changed = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                int first = a.getRGB(x, y);
                int second = b.getRGB(x, y);
                if (this.channelDifference(first, second, 0) > DITHER
                        || this.channelDifference(first, second, 8) > DITHER
                        || this.channelDifference(first, second, 16) > DITHER) {
                    changed++;
                }
            }
        }
        return (double) changed / a.getWidth() / a.getHeight();
    }

    private int channelDifference(int first, int second, int shift) {
        return Math.abs((first >> shift & 0xFF) - (second >> shift & 0xFF));
    }

    private void check(boolean holds, String failure) {
        if (!holds) {
            throw new AssertionError(failure);
        }
    }
}
