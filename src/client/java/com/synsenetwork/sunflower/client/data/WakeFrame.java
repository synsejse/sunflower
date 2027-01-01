package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * {@code WakeFrame} in {@code wake_field.slang}.
 *
 * @param shiftX       how many blocks the square of water has moved since the last frame
 * @param secondsAhead how much later the frame is than the last step
 * @param stirs        at most {@link #MAX_STIRS}
 * @param water        which blocks of the square are water, a bit for each along x and a row for each along z
 */
public record WakeFrame(int shiftX, int shiftZ, int steps, float secondsAhead, List<Stir> stirs, long[] water)
        implements ShaderStruct {
    /** {@code WAKE_BLOCKS} in {@code wakes.slang}. */
    public static final int BLOCKS = Long.SIZE;
    /** {@code CELLS_PER_BLOCK} in {@code wakes.slang}. */
    public static final int CELLS_PER_BLOCK = 8;
    /** {@code STEP_SECONDS} in {@code wake_field.slang}. */
    public static final float STEP_SECONDS = 1 / 60F;
    /** {@code MAX_STIRS} in {@code wake_field.slang}. */
    public static final int MAX_STIRS = 32;
    public static final int SIZE_BYTES = 32 + MAX_STIRS * Stir.SIZE_BYTES + BLOCKS * Long.BYTES;

    /**
     * Something that has moved within the surface of the water since the last frame.
     *
     * @param before      from the corner of the square, of which the height doesn't matter
     * @param depthBefore of the hollow that it pushes into the water, in blocks, and 0 without contact
     * @param radius      of that hollow
     */
    public record Stir(Vec3 before, Vec3 now, float depthBefore, float depthNow, float radius)
            implements ShaderStruct {
        private static final int SIZE_BYTES = 32;
        private static final Stir NONE = new Stir(Vec3.ZERO, Vec3.ZERO, 0, 0, 0);

        public Stir relativeTo(Vec3 corner) {
            return new Stir(this.before.subtract(corner), this.now.subtract(corner), this.depthBefore,
                    this.depthNow, this.radius);
        }

        @Override
        public void write(Std140Writer out) {
            out.put((float) this.before.x, (float) this.before.z)
                    .put((float) this.now.x, (float) this.now.z)
                    .put(this.depthBefore)
                    .put(this.depthNow)
                    .put(this.radius)
                    .alignToStruct();
        }
    }

    @Override
    public void write(Std140Writer out) {
        out.put(this.shiftX * CELLS_PER_BLOCK, this.shiftZ * CELLS_PER_BLOCK)
                .put(this.steps)
                .put(this.stirs.size())
                .put(this.secondsAhead)
                .alignToStruct();
        for (int i = 0; i < MAX_STIRS; i++) {
            (i < this.stirs.size() ? this.stirs.get(i) : Stir.NONE).write(out);
        }
        for (long row : this.water) {
            out.put(row);
        }
    }
}
