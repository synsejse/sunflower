package com.synsenetwork.sunflower.client.render.warp;

import net.minecraft.util.Mth;

/** Guesses where the camera turns to while a frame is traced, from how fast it has turned in the last frames. */
final class TurnPredictor {
    /** What the newest frame counts. Less lags behind the hand, more trembles with the events of the mouse. */
    private static final float NEWEST_SHARE = 0.5F;
    /** After a longer break, or a jump as with a teleport, what was before says nothing. */
    private static final double MAX_GAP_SECONDS = 0.25;
    private static final float MAX_STEP_DEGREES = 60;
    private static final double NS_PER_SECOND = 1_000_000_000;

    private boolean hasLast;
    private long lastNs;
    private float lastYaw;
    private float lastPitch;
    /** In degrees per second. */
    private float yawSpeed;
    private float pitchSpeed;

    /** Once per frame, with the angles that vanilla has given its camera. */
    void follow(float yaw, float pitch, long nowNs) {
        double seconds = (nowNs - this.lastNs) / NS_PER_SECOND;
        float yawStep = Mth.wrapDegrees(yaw - this.lastYaw);
        float pitchStep = pitch - this.lastPitch;
        boolean isContinuous = this.hasLast && seconds > 0 && seconds < MAX_GAP_SECONDS
                && Math.hypot(yawStep, pitchStep) < MAX_STEP_DEGREES;

        this.hasLast = true;
        this.lastNs = nowNs;
        this.lastYaw = yaw;
        this.lastPitch = pitch;
        this.yawSpeed = isContinuous ? this.smoothed(this.yawSpeed, (float) (yawStep / seconds)) : 0;
        this.pitchSpeed = isContinuous ? this.smoothed(this.pitchSpeed, (float) (pitchStep / seconds)) : 0;
    }

    /** Starts over as soon as the hand stops or turns around, or the camera would go on without it. */
    private float smoothed(float speed, float newest) {
        return newest * speed < 0 || newest == 0 ? 0 : Mth.lerp(NEWEST_SHARE, speed, newest);
    }

    CameraTurn after(double seconds) {
        return new CameraTurn((float) (this.yawSpeed * seconds), (float) (this.pitchSpeed * seconds));
    }

    void reset() {
        this.hasLast = false;
        this.yawSpeed = 0;
        this.pitchSpeed = 0;
    }
}
