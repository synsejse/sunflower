package com.synsenetwork.sunflower.client.render.warp;

import com.synsenetwork.sunflower.client.mixin.client.MouseHandlerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.joml.Quaternionf;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDL_Event;

/**
 * Looks ahead at mouse movement that vanilla has yet to apply. It stays in SDL's queue: vanilla polls it before the
 * next frame and turns the player by the same angles, so nothing is ever applied twice, and no other event is handled
 * in the middle of a frame. Render thread only, which is also the one that SDL wants to be called from.
 */
final class LateLatch implements AutoCloseable {
    /** A quarter of a second with the fastest mice. What exceeds it waits for the next frame. */
    private static final int MAX_EVENTS = 2048;
    /** From {@code Entity.turn}. */
    private static final float DEGREES_PER_UNIT = 0.15F;
    private static final float MAX_PITCH = 90;
    /** From {@code AbstractBoat.clampRotation}. */
    private static final float MAX_YAW_IN_BOAT = 105;

    private final SDL_Event.Buffer events = SDL_Event.malloc(MAX_EVENTS);
    private boolean closed;

    /**
     * Whether mouse movement turns this camera around its own eye. Vanilla's cinematic camera doesn't count, as it
     * smooths the movement over many frames.
     */
    boolean isPossible(Minecraft minecraft, CameraRenderState camera) {
        LocalPlayer player = minecraft.player;
        return player != null
                && minecraft.getCameraEntity() == player
                && camera.isFirstPerson
                && !player.isSleeping()
                && !minecraft.options.smoothCamera
                && minecraft.gui.screen() == null
                && minecraft.gui.overlay() == null
                && minecraft.isWindowActive()
                && minecraft.mouseHandler.isMouseGrabbed();
    }

    /** What {@code MouseHandler.turnPlayer} and {@code Entity.turn} will make of the movement so far. */
    CameraTurn pendingTurn(Minecraft minecraft) {
        MouseHandlerAccessor mouse = (MouseHandlerAccessor) minecraft.mouseHandler;
        double movedX = mouse.sunflower$accumulatedDX();
        double movedY = mouse.sunflower$accumulatedDY();

        SDLEvents.SDL_PumpEvents();
        int count = SDLEvents.SDL_PeepEvents(this.events, SDLEvents.SDL_PEEKEVENT,
                SDLEvents.SDL_EVENT_MOUSE_MOTION, SDLEvents.SDL_EVENT_MOUSE_MOTION);
        boolean ignoreNext = mouse.sunflower$ignoreFirstMove();
        for (int i = 0; i < count; i++) {
            SDL_Event event = this.events.get(i);
            if (SDLEvents.SDL_GetWindowFromEvent(event) != minecraft.getWindow().handle()) {
                continue;
            }
            if (ignoreNext) {
                ignoreNext = false;
                continue;
            }

            movedX += event.motion().xrel();
            movedY += event.motion().yrel();
        }

        if (movedX == 0 && movedY == 0) {
            return CameraTurn.NONE;
        }

        LocalPlayer player = minecraft.player;
        double root = minecraft.options.sensitivity().get() * 0.6F + 0.2F;
        double sensitivity = root * root * root * (player.isScoping() ? 1 : 8);
        double unitsX = movedX * sensitivity * (minecraft.options.invertMouseX().get() ? -1 : 1);
        double unitsY = movedY * sensitivity * (minecraft.options.invertMouseY().get() ? -1 : 1);

        return this.withinLimits(player, (float) unitsX * DEGREES_PER_UNIT, (float) unitsY * DEGREES_PER_UNIT);
    }

    /** As far as vanilla lets the player turn: neither past straight up or down, nor all the way around in a boat. */
    CameraTurn withinLimits(LocalPlayer player, float yaw, float pitch) {
        float allowedYaw = yaw;
        if (player.getVehicle() instanceof AbstractBoat boat) {
            float fromBow = Mth.wrapDegrees(player.getYRot() - boat.getYRot());
            allowedYaw = Mth.clamp(fromBow + yaw, -MAX_YAW_IN_BOAT, MAX_YAW_IN_BOAT) - fromBow;
        }
        float allowedPitch = Mth.clamp(player.getXRot() + pitch, -MAX_PITCH, MAX_PITCH) - player.getXRot();
        return new CameraTurn(allowedYaw, allowedPitch);
    }

    /** How the world turns around the eye of {@code camera} if the camera makes this turn. */
    Quaternionf worldRotation(CameraRenderState camera, CameraTurn turn) {
        Quaternionf turned = this.orientation(camera.yRot + turn.yawDegrees(), camera.xRot + turn.pitchDegrees());
        return this.orientation(camera.yRot, camera.xRot).mul(turned.conjugate());
    }

    /** As {@code Camera.setRotation}. */
    private Quaternionf orientation(float yaw, float pitch) {
        return new Quaternionf().rotationYXZ(Mth.PI - yaw * Mth.DEG_TO_RAD, -pitch * Mth.DEG_TO_RAD, 0);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.events.free();
    }
}
