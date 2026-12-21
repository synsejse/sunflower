package com.synsenetwork.sunflower.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.synsenetwork.sunflower.client.config.SelectionOutlineStyle;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.warp.CameraTurn;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;

/** The frame warp: against the same view when it is really traced, at its edges, and fed by a mouse. */
final class WarpScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");

    private static final String PLACE = "14.823 87 58.499 ";
    /** Away from the river, whose textures move. */
    private static final float YAW = -25;
    private static final float PITCH = 23;
    private static final CameraTurn SMALL_TURN = new CameraTurn(5, -3);
    private static final CameraTurn RIGHT_TURN = new CameraTurn(5, 0);
    /** What a lead of 60 % makes of {@link #RIGHT_TURN} if the guess is right. */
    private static final CameraTurn RIGHT_LEAD = new CameraTurn(3, 0);
    private static final CameraTurn LONG_TURN = new CameraTurn(10, 0);
    private static final CameraTurn WRONG_LEAD = new CameraTurn(8, -5);

    /** Of 255, how much dither can change a channel between two frames. */
    private static final int DITHER = 4;
    /** Seagrass and foam move between frames. If it blurred or shifted, it would be most of the picture. */
    private static final double MAX_CHANGED_SHARE = 0.03;
    /** Leaves are finer than a pixel, so that the turned picture can't match a traced one everywhere. */
    private static final double MIN_IMPROVEMENT = 4;
    private static final double MAX_ANGLE_ERROR = 1e-3;

    /** What {@code display_mapping.slang} tints made up edges with, and how much. */
    private static final int MADE_UP_TINT = 0xFF00FF;
    private static final double TINT_SHARE = 0.45;
    private static final int TINT_TOLERANCE = 8;

    private static final int STEADY_FRAMES = 8;
    private static final float DEGREES_PER_FRAME = 2;
    /** From {@code Entity.turn}. */
    private static final float DEGREES_PER_MOUSE_UNIT = 0.15F;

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
        this.predictTurns();
        this.openScreens();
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
            config.softSunShadows = false;
            config.taa = false;
            config.frameWarp = false;
        });
        BufferedImage traced = this.picture("warp_traced");
        BufferedImage again = this.picture("warp_traced_again");

        this.configure(config -> config.frameWarp = true);
        this.turnBy(CameraTurn.NONE, CameraTurn.NONE);
        BufferedImage unturned = this.picture("warp_turned_by_nothing");
        // Leave the vignette on. It stays at the corners even when the picture turns.
        this.turnBy(CameraTurn.NONE, SMALL_TURN);
        BufferedImage turned = this.picture("warp_turned");
        this.turnBy(WRONG_LEAD, CameraTurn.NONE);
        BufferedImage turnedBack = this.picture("warp_turned_back_from_lead");
        this.measureEdges();
        this.inactiveMargin();
        this.showHiddenEntity();
        this.stopTurning();

        this.configure(config -> config.frameWarp = false);
        this.goTo(NOON, PLACE + (YAW + SMALL_TURN.yawDegrees()) + " " + (PITCH + SMALL_TURN.pitchDegrees()), 20);
        BufferedImage truth = this.picture("warp_truth");

        double changed = this.changedShare(traced, unturned);
        double turnedError = this.difference(truth, turned);
        double tracedError = this.difference(truth, traced);
        double turnedBackError = this.difference(traced, turnedBack);
        LOGGER.info("Frame warp: {} of the pixels change between two frames, {} if one is turned by nothing",
                this.changedShare(traced, again), changed);
        LOGGER.info("Frame warp: the turned picture is off by {} from a traced one, the original by {}",
                turnedError, tracedError);
        LOGGER.info("Frame warp: a picture that was traced ahead and turned back is off by {}", turnedBackError);
        this.check(changed < MAX_CHANGED_SHARE, "A turn by nothing changes pixels");
        this.check(turnedError * MIN_IMPROVEMENT < tracedError, "The turned picture is misplaced");
        this.check(turnedBackError * MIN_IMPROVEMENT < tracedError, "The picture doesn't come back from its lead");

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
            config.softSunShadows = defaults.softSunShadows;
            config.taa = defaults.taa;
            config.frameWarp = true;
        });
    }

    /** How much of the picture has to be made up with a margin around it, and when it is traced ahead. */
    private void measureEdges() {
        double bare = this.madeUpShare("warp_edges_bare", 0, CameraTurn.NONE);
        double led = this.madeUpShare("warp_edges_led", 0, RIGHT_LEAD);
        double margin = this.madeUpShare("warp_edges_margin", 8, CameraTurn.NONE);
        double both = this.madeUpShare("warp_edges_margin_and_led", 8, RIGHT_LEAD);
        double wide = this.madeUpShare("warp_edges_wide_margin", 20, CameraTurn.NONE);
        this.configure(config -> config.frameWarpOverscan = new SunflowerConfig().frameWarpOverscan);

        LOGGER.info("Frame warp: turning by {} degrees, this share is made up: {} without a margin, {} traced ahead, "
                        + "{} with a margin of 8 %, {} with both, {} with a margin of 20 %",
                RIGHT_TURN.yawDegrees(), bare, led, margin, both, wide);
        this.check(bare > 0.02, "The tint of the edges isn't recognized");
        this.check(both == 0, "Edges are made up despite the margin and the lead");
    }

    /** A forced latch traces every edge. Third person normally only needs the part on screen and its filters. */
    private void inactiveMargin() {
        this.context.runOnClient(client -> client.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        this.configure(config -> config.frameWarpOverscan = SunflowerConfig.MAX_FRAME_WARP_OVERSCAN);
        this.turnBy(CameraTurn.NONE, CameraTurn.NONE);
        BufferedImage full = this.picture("warp_third_person_full");
        int generation = this.imageGeneration();
        this.stopTurning();
        this.context.waitTicks(15);
        BufferedImage cropped = this.picture("warp_third_person");
        this.check(!this.context.computeOnClient(client -> SunflowerRenderer.instance().frameWarp().stats().active()),
                "Third person still latches the mouse");
        this.check(this.imageGeneration() == generation, "Inactive margins reallocate the picture");
        this.check(this.changedShare(full, cropped) < MAX_CHANGED_SHARE, "Inactive margins change the visible picture");
        this.context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
        this.configure(config -> config.frameWarpOverscan = new SunflowerConfig().frameWarpOverscan);
    }

    /** A pig so far to the right that vanilla would leave it out, as its camera hasn't turned yet. */
    private void showHiddenEntity() {
        this.run("summon pig 2.15 83.2 73.18 {NoAI:1b,NoGravity:1b,Tags:[\"hidden\"]}");
        this.turnBy(CameraTurn.NONE, CameraTurn.NONE);
        this.context.waitTicks(20);
        this.screenshot("warp_entity_out_of_view");
        this.turnBy(LONG_TURN, LONG_TURN);
        this.screenshot("warp_entity_traced_ahead");
        this.run("kill @e[tag=hidden]");
    }

    private double madeUpShare(String name, int overscanPercent, CameraTurn lead) {
        this.configure(config -> config.frameWarpOverscan = overscanPercent);
        this.turnBy(lead, RIGHT_TURN);
        BufferedImage plain = this.picture(name);
        this.configure(config -> config.frameWarpDebug = true);
        BufferedImage tinted = this.picture(name + "_tinted");
        this.configure(config -> config.frameWarpDebug = false);

        int madeUp = 0;
        for (int y = 0; y < plain.getHeight(); y++) {
            for (int x = 0; x < plain.getWidth(); x++) {
                madeUp += this.isMadeUp(plain.getRGB(x, y), tinted.getRGB(x, y)) ? 1 : 0;
            }
        }
        return (double) madeUp / plain.getWidth() / plain.getHeight();
    }

    private boolean isMadeUp(int plain, int tinted) {
        int change = 0;
        for (int shift = 0; shift < 24; shift += 8) {
            int before = plain >> shift & 0xFF;
            int after = tinted >> shift & 0xFF;
            double expected = before + ((MADE_UP_TINT >> shift & 0xFF) - before) * TINT_SHARE;
            if (Math.abs(after - expected) > TINT_TOLERANCE) {
                return false;
            }
            change = Math.max(change, Math.abs(after - before));
        }
        return change > 2 * TINT_TOLERANCE;
    }

    /** With vanilla's block outline, the hand and the HUD, which have to stay on the block and on the screen. */
    private void showEdges() {
        this.screenshot("warp_outline_traced");
        this.turnBy(CameraTurn.NONE, new CameraTurn(12, -8));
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
        this.turnBy(CameraTurn.NONE, new CameraTurn(-16, 0));
        this.lookRight(10);
        this.screenshot("warp_back_tinted");
        this.configure(config -> config.frameWarpDebug = false);
        this.lookRight(-10);
        this.context.waitTicks(5);
        this.lookRight(10);
        this.screenshot("warp_back");
        this.lookRight(-10);
        this.stopTurning();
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
        this.renderFrame(client);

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

    private void renderFrame(Minecraft client) {
        client.gameRenderer.update(client.getDeltaTracker());
        client.gameRenderer.extract(client.getDeltaTracker(), true);
        client.gameRenderer.render();
        RenderSystem.getDevice().createCommandEncoder().submit();
    }

    /** A steady turn has to be led, and neither a stop nor the way back may be. */
    private void predictTurns() {
        this.context.runOnClient(client -> {
            client.player.setXRot(20);
            CameraTurn steady = this.leadAfterTurning(client, STEADY_FRAMES, DEGREES_PER_FRAME);
            CameraTurn stopped = this.leadAfterTurning(client, 1, 0);
            this.leadAfterTurning(client, STEADY_FRAMES, DEGREES_PER_FRAME);
            CameraTurn reversed = this.leadAfterTurning(client, 1, -DEGREES_PER_FRAME);
            CameraTurn back = this.leadAfterTurning(client, STEADY_FRAMES, -DEGREES_PER_FRAME);

            LOGGER.info("Frame warp: turning by {} degrees per frame leads by {}, stopping by {}, turning around by {} "
                            + "and then {}",
                    DEGREES_PER_FRAME, steady.yawDegrees(), stopped.yawDegrees(), reversed.yawDegrees(),
                    back.yawDegrees());
            this.check(steady.yawDegrees() > 0 && steady.yawDegrees() < DEGREES_PER_FRAME, "A steady turn isn't led");
            this.check(back.yawDegrees() < 0 && back.yawDegrees() > -DEGREES_PER_FRAME, "The way back isn't led");
            this.check(stopped.degrees() == 0 && reversed.degrees() == 0, "The lead goes on without the hand");
        });
    }

    private CameraTurn leadAfterTurning(Minecraft client, int frames, float degrees) {
        for (int i = 0; i < frames; i++) {
            client.player.turn(degrees / DEGREES_PER_MOUSE_UNIT, 0);
            this.renderFrame(client);
        }
        return SunflowerRenderer.instance().frameWarp().lastLead();
    }

    /** Menus turn off late latching without resizing the images. */
    private void openScreens() {
        this.goTo(MORNING, "14.823 64 58.499 -72.3 4.2", 20);
        int generation = this.imageGeneration();
        this.context.setScreen(() -> new PauseScreen(true));
        this.context.waitTicks(10);
        this.screenshot("warp_paused");
        this.context.setScreen(() -> new InventoryScreen(Minecraft.getInstance().player));
        this.context.waitTicks(10);
        this.screenshot("warp_inventory");
        this.context.setScreen(() -> null);
        this.context.waitTicks(10);
        this.screenshot("warp_screens_closed");
        this.check(this.imageGeneration() == generation, "Opening a screen makes new images");
    }

    private int imageGeneration() {
        return this.context.computeOnClient(client -> SunflowerRenderer.instance().imageGeneration());
    }

    private void toggleByKey() {
        this.goTo(MORNING, "14.823 64 58.499 -72.3 4.2", 20);
        this.turnBy(RIGHT_LEAD, RIGHT_TURN);
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(true));
        this.context.waitTicks(20);
        this.screenshot("warp_f3");
        this.stopTurning();
        this.context.runOnClient(client -> client.debugEntries.setOverlayVisible(false));

        this.context.getInput().pressKey(InputConstants.KEY_F8);
        this.context.waitTicks(5);
        this.check(!this.isOn(), "F8 doesn't switch the frame warp off");
        this.screenshot("warp_toggled_off");
        this.context.getInput().pressKey(InputConstants.KEY_F8);
        this.context.waitTicks(5);
        this.check(this.isOn(), "F8 doesn't switch the frame warp on again");
        this.reloadShaders();
        this.turnBy(CameraTurn.NONE, SMALL_TURN);
        this.screenshot("warp_after_reload");
        this.context.takeScreenshot(TestScreenshotOptions.of("warp_resized").withDestinationDir(SCREENSHOTS)
                .withSize(1600, 900));
        this.stopTurning();
    }

    private boolean isOn() {
        return this.context.computeOnClient(client -> SunflowerConfig.HANDLER.instance().frameWarp);
    }

    private void turnBy(CameraTurn lead, CameraTurn turn) {
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp().setTestTurn(lead, turn));
        this.context.waitTicks(2);
    }

    private void stopTurning() {
        this.context.runOnClient(client -> SunflowerRenderer.instance().frameWarp().clearTestTurn());
        this.context.waitTicks(2);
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
