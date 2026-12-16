package com.synsenetwork.sunflower.client.scene.foliage;

import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import net.minecraft.world.phys.Vec3;

/**
 * What moves the foliage of one frame.
 *
 * @param camera         where the waves have the camera, from {@link #waveCamera}
 * @param seconds        {@code Frame.seconds}
 * @param leafStrength   how far leaves and vines move, from 0 to 1
 * @param plantStrength  the same for everything that grows from the ground
 */
public record FoliageWind(Vec3 camera, float seconds, float leafStrength, float plantStrength) {
    /** Of {@code FoliageWind} in {@code waving.slang}, with its padding. */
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

    /** Writes {@code FoliageWind}, whose padding is up to whatever comes next. */
    public void write(Std140Writer out) {
        out.alignToStruct().put(this.camera).put(this.seconds).put(this.leafStrength).put(this.plantStrength)
                .alignToStruct();
    }
}
