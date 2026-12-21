package com.synsenetwork.sunflower.client.render.warp;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.EarlySubmit;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Turns the exposed picture to where the mouse points by then, as NVIDIA's Reflex 2 does. Ray tracing takes most of a
 * frame, so waiting for it and then reading the mouse again takes that time out of the delay between hand and eye.
 * So that little is missing at the edges, more is traced than the display shows, and ahead of where the camera turns.
 * This part decides when and how far; {@link FrameWarpPass} does it on the GPU. The turned picture goes to
 * the queue as soon as it is recorded, while vanilla prepares the overlays.
 */
public final class FrameWarp implements AutoCloseable {
    /** Keep neighbours for reconstruction, sharpening and the half-resolution volumetric filter. */
    private static final int FILTER_BORDER_PIXELS = 4;
    /** Beyond it, as after a long hitch, hardly anything on screen would still be traced. */
    private static final float MAX_TURN_DEGREES = 45;
    /** So that a wrong guess leaves most of the screen traced. */
    private static final float MAX_YAW_LEAD = 12;
    private static final float MAX_PITCH_LEAD = 8;
    private static final double MAX_LEAD_SECONDS = 0.1;
    private static final float MAX_CULLING_HALF_ANGLE = 85 * Mth.DEG_TO_RAD;
    /** The share that each frame has in the averages. */
    private static final double AVERAGE_WEIGHT = 0.1;
    private static final double NS_PER_MS = 1_000_000;
    private static final double NS_PER_SECOND = 1_000_000_000;

    /**
     * For F3, with averages over the last frames.
     *
     * @param leadDegrees how far ahead of the camera the frames were traced
     * @param turnDegrees how far the exposed pictures then had to be turned
     */
    public record Stats(boolean enabled, boolean active, int overscanPercent, double waitMs, double leadDegrees,
                        double turnDegrees) {
    }

    private final LateLatch latch = new LateLatch();
    private final TurnPredictor predictor = new TurnPredictor();
    private final EarlySubmit earlySubmit;
    private final ProjectionMatrixBuffer vanillaProjection = new ProjectionMatrixBuffer("sunflower frame warp");
    private @Nullable CameraTurn testLead;
    private @Nullable CameraTurn testTurn;
    private CameraTurn lead = CameraTurn.NONE;
    private CameraTurn lastTurn = CameraTurn.NONE;
    private boolean active;
    private long beganNs;
    /** From there to the last late latch. */
    private double lastTraceSeconds;
    private double averageWaitMs;
    private double averageLeadDegrees;
    private double averageTurnDegrees;

    public FrameWarp(SunflowerVulkanContext ctx) {
        this.earlySubmit = new EarlySubmit(ctx);
    }

    /**
     * How many pixels to trace for those that the display shows in one direction. The same number is added on both
     * sides, so without a turn each traced pixel lies exactly on one of the display's. This only depends on settings:
     * new images for every opened screen would cost far more than the margin does.
     */
    public int tracedPixels(int shownPixels, boolean showsDebugView) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        return config.frameWarp && !showsDebugView
                ? shownPixels + 2 * Math.round(shownPixels * this.overscanPercent(config) / 200F)
                : shownPixels;
    }

    /** Unused pixels per side at tracing resolution, after {@link #beginFrame} decides whether the camera can turn. */
    public int unusedMargin(int shownPixels, int picturePixels, int tracedPixels) {
        if (this.active || shownPixels == picturePixels) {
            return 0;
        }

        int margin = (picturePixels - shownPixels) / 2;
        return Math.max(0, (int) ((long) margin * tracedPixels / picturePixels) - FILTER_BORDER_PIXELS);
    }

    /** Only an edited file can be outside of this range. */
    private int overscanPercent(SunflowerConfig config) {
        return Math.clamp(config.frameWarpOverscan, 0, SunflowerConfig.MAX_FRAME_WARP_OVERSCAN);
    }

    /**
     * Widens what vanilla culls entities, block entities and particles by, to all that a frame may be traced for. The
     * lead isn't known yet, so there is room for the longest.
     */
    public void widenForCulling(Matrix4f projection) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        if (!config.frameWarp) {
            return;
        }

        float scale = 1 + this.overscanPercent(config) / 100F;
        boolean leads = config.frameWarpRenderAhead > 0;
        projection.m00(this.widened(projection.m00(), scale, leads ? MAX_YAW_LEAD : 0));
        projection.m11(this.widened(projection.m11(), scale, leads ? MAX_PITCH_LEAD : 0));
    }

    private float widened(float focalLength, float scale, float leadDegrees) {
        double halfAngle = Math.atan(scale / focalLength) + leadDegrees * Mth.DEG_TO_RAD;
        return (float) (1 / Math.tan(Math.min(halfAngle, MAX_CULLING_HALF_ANGLE)));
    }

    /**
     * Once per frame. Decides whether to split the frame at {@link #latch}, and how far ahead
     * of the camera it is traced.
     */
    public void beginFrame(CameraRenderState camera, boolean showsDebugView) {
        Minecraft minecraft = Minecraft.getInstance();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.active = config.frameWarp && !showsDebugView
                && (this.testTurn != null || this.latch.isPossible(minecraft, camera));
        this.lead = CameraTurn.NONE;
        this.lastTurn = CameraTurn.NONE;
        if (!this.active) {
            this.predictor.reset();
            return;
        }

        this.beganNs = System.nanoTime();
        if (this.testTurn != null) {
            this.lead = this.testLead;
            return;
        }

        this.predictor.follow(camera.yRot, camera.xRot, this.beganNs);
        CameraTurn guess = this.predictor.after(
                this.lastTraceSeconds * Math.clamp(config.frameWarpRenderAhead, 0F, 1F));
        this.lead = this.latch.withinLimits(minecraft.player,
                Math.clamp(guess.yawDegrees(), -MAX_YAW_LEAD, MAX_YAW_LEAD),
                Math.clamp(guess.pitchDegrees(), -MAX_PITCH_LEAD, MAX_PITCH_LEAD));
    }

    /** Whether this frame is split at {@link #latch}. */
    public boolean isActive() {
        return this.active;
    }

    /** {@code view} from where the frame is traced, which is ahead of vanilla's camera while that turns. */
    public CameraView ahead(CameraView view, CameraRenderState camera) {
        return this.lead.degrees() == 0 ? view : view.turned(this.latch.worldRotation(camera, this.lead));
    }

    /**
     * Waits until the GPU has traced the frame, and returns the view that the camera has turned to since, or
     * {@code shown} itself if it hasn't.
     *
     * @param shown what vanilla's camera saw when the frame began, whatever has been traced
     */
    public CameraView latch(CameraView shown, CameraRenderState camera) {
        double waitMs = this.earlySubmit.submitAndWait() / NS_PER_MS;
        this.lastTraceSeconds = Math.min((System.nanoTime() - this.beganNs) / NS_PER_SECOND, MAX_LEAD_SECONDS);
        this.lastTurn = this.testTurn != null
                ? this.testTurn
                : this.latch.pendingTurn(Minecraft.getInstance()).limitedTo(MAX_TURN_DEGREES);

        double residual = Math.hypot(this.lastTurn.yawDegrees() - this.lead.yawDegrees(),
                this.lastTurn.pitchDegrees() - this.lead.pitchDegrees());
        this.averageWaitMs += (waitMs - this.averageWaitMs) * AVERAGE_WEIGHT;
        this.averageLeadDegrees += (this.lead.degrees() - this.averageLeadDegrees) * AVERAGE_WEIGHT;
        this.averageTurnDegrees += (residual - this.averageTurnDegrees) * AVERAGE_WEIGHT;
        if (this.lastTurn.degrees() == 0) {
            return shown;
        }

        CameraView turned = shown.turned(this.latch.worldRotation(camera, this.lastTurn));
        this.turnVanilla(turned, camera);
        return turned;
    }

    /**
     * Makes everything that vanilla still draws into the world follow: name tags, cracks in blocks, its block outline.
     * Their vertices and the rotation of the view have been uploaded long before, so the projection has to do it. The
     * hand and the HUD have their own and stay where they are.
     */
    private void turnVanilla(CameraView turned, CameraRenderState camera) {
        Matrix4f viewToWorld = camera.viewRotationMatrix.invert(new Matrix4f());
        Matrix4f projection = turned.worldToClip().mul(viewToWorld, new Matrix4f());
        RenderSystem.setProjectionMatrix(this.vanillaProjection.getBuffer(projection), ProjectionType.PERSPECTIVE);
    }

    /** The world can be drawn while the CPU records vanilla's overlays and the HUD. */
    public void submitPicture() {
        this.earlySubmit.submit();
    }

    /** Forgets how the camera has turned, as after a change of world. */
    public void resetHistory() {
        this.predictor.reset();
    }

    public Stats stats() {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        return new Stats(config.frameWarp, this.active, this.overscanPercent(config), this.averageWaitMs,
                this.averageLeadDegrees, this.averageTurnDegrees);
    }

    /** How far ahead of the camera the last frame has been traced. */
    public CameraTurn lastLead() {
        return this.lead;
    }

    /** How far the camera has turned while the last frame was traced. */
    public CameraTurn lastTurn() {
        return this.lastTurn;
    }

    /** Takes the place of the mouse and of the guess ahead until {@link #clearTestTurn}. For automated tests. */
    public void setTestTurn(CameraTurn lead, CameraTurn turn) {
        this.testLead = lead;
        this.testTurn = turn;
    }

    public void clearTestTurn() {
        this.testLead = null;
        this.testTurn = null;
    }

    @Override
    public void close() {
        this.latch.close();
        this.earlySubmit.close();
        this.vanillaProjection.close();
    }
}
