package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vk.EarlySubmit;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Turns the finished picture to where the mouse points by then, as NVIDIA's Reflex 2 does. Ray tracing takes most of a
 * frame, so waiting for it and then reading the mouse again takes that time out of the delay between hand and eye.
 * This part decides when and how far; {@link FrameWarpPass} does it on the GPU.
 */
public final class FrameWarp implements AutoCloseable {
    /** Beyond it, as after a long hitch, hardly anything on screen would still be traced. */
    private static final float MAX_TURN_DEGREES = 45;
    /** The share that each frame has in the averages. */
    private static final double AVERAGE_WEIGHT = 0.1;
    private static final double NS_PER_MS = 1_000_000;

    /** For F3. {@code waitMs} and {@code turnDegrees} are averages over the last frames. */
    public record Stats(boolean enabled, boolean active, double waitMs, double turnDegrees) {
    }

    private final LateLatch latch = new LateLatch();
    private final EarlySubmit earlySubmit;
    private final ProjectionMatrixBuffer vanillaProjection = new ProjectionMatrixBuffer("sunflower frame warp");
    private @Nullable CameraTurn testTurn;
    private CameraTurn lastTurn = CameraTurn.NONE;
    private boolean active;
    private double averageWaitMs;
    private double averageTurnDegrees;

    FrameWarp(VkContext ctx) {
        this.earlySubmit = new EarlySubmit(ctx);
    }

    /** Decides whether this frame is submitted in two parts, with {@link #latch} in between. */
    boolean begin(CameraRenderState camera, boolean showsDebugView) {
        this.active = SunflowerConfig.HANDLER.instance().frameWarp && !showsDebugView
                && (this.testTurn != null || this.latch.isPossible(Minecraft.getInstance(), camera));
        if (!this.active) {
            this.lastTurn = CameraTurn.NONE;
        }
        return this.active;
    }

    /**
     * Waits until the GPU has traced the frame, and returns the view that the camera has turned to since, or
     * {@code traced} itself if it hasn't.
     */
    CameraView latch(CameraView traced, CameraRenderState camera) {
        double waitMs = this.earlySubmit.submitAndWait() / NS_PER_MS;
        this.lastTurn = this.testTurn != null
                ? this.testTurn
                : this.latch.pendingTurn(Minecraft.getInstance()).limitedTo(MAX_TURN_DEGREES);
        this.averageWaitMs += (waitMs - this.averageWaitMs) * AVERAGE_WEIGHT;
        this.averageTurnDegrees += (this.lastTurn.degrees() - this.averageTurnDegrees) * AVERAGE_WEIGHT;
        if (this.lastTurn.degrees() == 0 && this.testTurn == null) {
            return traced;
        }

        CameraView turned = traced.turned(this.latch.worldRotation(camera, this.lastTurn));
        this.turnVanilla(turned, camera);
        return turned;
    }

    /**
     * Makes everything that vanilla still draws into the world follow: name tags, cracks in blocks, its block outline.
     * Their vertices and the rotation of the view have been uploaded long before, so the projection has to do it. The
     * hand and the HUD have their own and stay where they are.
     */
    private void turnVanilla(CameraView turned, CameraRenderState camera) {
        Matrix4f projection = turned.worldToClip().mul(camera.viewRotationMatrix.invert(new Matrix4f()), new Matrix4f());
        RenderSystem.setProjectionMatrix(this.vanillaProjection.getBuffer(projection), ProjectionType.PERSPECTIVE);
    }

    Stats stats() {
        return new Stats(SunflowerConfig.HANDLER.instance().frameWarp, this.active, this.averageWaitMs,
                this.averageTurnDegrees);
    }

    /** How far the last frame has been turned. */
    public CameraTurn lastTurn() {
        return this.lastTurn;
    }

    /** Takes the place of the mouse until it is set back to {@code null}. For automated tests. */
    public void setTestTurn(@Nullable CameraTurn turn) {
        this.testTurn = turn;
    }

    @Override
    public void close() {
        this.latch.close();
        this.earlySubmit.close();
        this.vanillaProjection.close();
    }
}
