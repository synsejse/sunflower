package com.synsenetwork.sunflower.client.scene;

import net.minecraft.world.phys.Vec3;

import java.nio.ByteBuffer;

/**
 * What moves the foliage of one frame.
 *
 * @param camera         where the waves have the camera, from {@link #waveCamera}
 * @param seconds        {@code Frame.seconds}
 * @param leafStrength   how far leaves and vines move, from 0 to 1
 * @param plantStrength  the same for everything that grows from the ground
 */
public record Wind(Vec3 camera, float seconds, float leafStrength, float plantStrength) {
    /** Of {@code Wind} in {@code waving.slang}, with its padding. */
    public static final int SIZE_BYTES = 32;

    /**
     * Waves repeat after this many blocks, which keeps positions exact in floats. A multiple, to within 0.0003, of the
     * periods of all sines in {@code waving.slang}, 2 pi and 8/3 pi, so that no seam shows.
     */
    private static final double PERIOD_BLOCKS = 2840;

    public static Vec3 waveCamera(Vec3 camera) {
        return new Vec3(camera.x - Math.floor(camera.x / PERIOD_BLOCKS) * PERIOD_BLOCKS, camera.y,
                camera.z - Math.floor(camera.z / PERIOD_BLOCKS) * PERIOD_BLOCKS);
    }

    boolean isStill() {
        return this.leafStrength <= 0 && this.plantStrength <= 0;
    }

    /** Writes {@link #SIZE_BYTES}. */
    public void write(ByteBuffer out, int offset) {
        out.putFloat(offset, (float) this.camera.x)
                .putFloat(offset + 4, (float) this.camera.y)
                .putFloat(offset + 8, (float) this.camera.z)
                .putFloat(offset + 12, this.seconds)
                .putFloat(offset + 16, this.leafStrength)
                .putFloat(offset + 20, this.plantStrength)
                .putInt(offset + 24, 0)
                .putInt(offset + 28, 0);
    }
}
