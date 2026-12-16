package com.synsenetwork.sunflower.client.render.warp;

/** Changes to vanilla's camera angles, in degrees: to the right, and down. */
public record CameraTurn(float yawDegrees, float pitchDegrees) {
    public static final CameraTurn NONE = new CameraTurn(0, 0);

    public float degrees() {
        return (float) Math.hypot(this.yawDegrees, this.pitchDegrees);
    }

    /** The same direction, but no farther than {@code degrees}. */
    CameraTurn limitedTo(float degrees) {
        float scale = Math.min(1, degrees / Math.max(this.degrees(), Float.MIN_NORMAL));
        return scale == 1 ? this : new CameraTurn(this.yawDegrees * scale, this.pitchDegrees * scale);
    }
}
