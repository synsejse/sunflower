package com.synsenetwork.sunflower.client.render;

/** A value that follows its target gradually, like the {@code smooth} uniforms of Iris. */
final class Smoothed {
    private final float riseSeconds;
    private final float fallSeconds;
    private float value;

    /**
     * @param riseSeconds the time in which it gets halfway to a higher target
     * @param fallSeconds the same for a lower one
     */
    Smoothed(float riseSeconds, float fallSeconds) {
        this.riseSeconds = riseSeconds;
        this.fallSeconds = fallSeconds;
    }

    /** @param seconds since the last update, infinite to arrive at once */
    float follow(float target, float seconds) {
        float halfLife = target > this.value ? this.riseSeconds : this.fallSeconds;
        this.value = target + (this.value - target) * (float) Math.pow(0.5, seconds / halfLife);
        return this.value;
    }

    float value() {
        return this.value;
    }
}
