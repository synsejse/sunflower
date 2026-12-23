package com.synsenetwork.sunflower.client.nrd;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector2fc;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The camera and the state of the history, {@code nrd::CommonSettings}. Both views are of the same world space.
 *
 * @param viewToClip      perspective projection without any offset or roll, and without the jitter. NRD takes images to
 *                        be stored top-down, so the y row is negated for images whose row 0 is at the bottom
 * @param worldToView     rigid: NRD inverts it as an orthonormal matrix
 * @param prevViewToClip  the previous frame's, like {@code viewToClip}
 * @param prevWorldToView the previous frame's, from this frame's world space
 * @param jitter          how far off the middle of their pixels this frame's camera rays go, in pixels of the stored
 *                        image ({@code frame.jitter} in frame.slang). SIGMA finds a pixel's history with this and
 *                        {@code prevJitter}
 * @param prevJitter      the previous frame's
 * @param index           one more than in the previous frame, unless {@code restarts}
 * @param frameMs         since the previous frame
 * @param restarts        whether to forget all history, and clear the images that hold it
 * @param hasConfidence   whether {@code IN_DIFF_CONFIDENCE} and {@code IN_SPEC_CONFIDENCE} say how much of it to keep
 * @param hasTolerance    whether {@code IN_DISOCCLUSION_THRESHOLD_MIX} says where to keep that of another surface.
 *                        SIGMA doesn't look at it
 */
public record NrdFrame(Matrix4fc viewToClip, Matrix4fc worldToView, Matrix4fc prevViewToClip, Matrix4fc prevWorldToView,
                       Vector2fc jitter, Vector2fc prevJitter, int index, float frameMs, boolean restarts,
                       boolean hasConfidence, boolean hasTolerance) {
    private static final int SIZE_BYTES = 452;
    private static final int MATRIX_BYTES = 64;

    /** Motion vectors hold {@code previous - current} of a negative view depth, but NRD's is positive. */
    private static final float MOTION_Z_SCALE = -1;
    /** Pixels farther away are sky, see {@code SKY_VIEW_Z} in {@code frame.slang}. */
    private static final float DENOISING_RANGE = 500_000;
    /**
     * How far a surface may be from the one before it to keep its history, as a share of the height of the view at its
     * distance. RELAX goes from the first to the second as {@code IN_DISOCCLUSION_THRESHOLD_MIX} goes from 0 to 1.
     */
    private static final float DISOCCLUSION_THRESHOLD = 0.01f;
    private static final float DISOCCLUSION_THRESHOLD_ALTERNATE = 1;

    /** {@code nrd::AccumulationMode}, a byte */
    private static final int ACCUMULATION_CONTINUE = 0;
    private static final int ACCUMULATION_CLEAR_AND_RESTART = 2;

    // NRD's defaults for what our build leaves out. C++ would fill them in by itself.
    private static final float NO_MATERIAL_ID = 999;
    private static final float STRAND_THICKNESS = 80e-6f;
    private static final short NO_PRINTF = 9999;

    /** Member by member, in the order of the struct. */
    MemorySegment write(Arena arena, int width, int height) {
        MemorySegment segment = arena.allocate(SIZE_BYTES, Float.BYTES);
        ByteBuffer out = segment.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);

        Matrix4fc prevWorldToWorld = new Matrix4f();
        for (Matrix4fc matrix : new Matrix4fc[]{this.viewToClip, this.prevViewToClip, this.worldToView,
                this.prevWorldToView, prevWorldToWorld}) {
            matrix.get(out);
            out.position(out.position() + MATRIX_BYTES);
        }
        out.putFloat(1).putFloat(1).putFloat(MOTION_Z_SCALE);
        out.putFloat(0).putFloat(0).putFloat(0); // motionVectorBias
        out.putFloat(this.jitter.x()).putFloat(this.jitter.y());
        out.putFloat(this.prevJitter.x()).putFloat(this.prevJitter.y());
        // resourceSize, resourceSizePrev, rectSize, rectSizePrev: new images restart, so the size never differs.
        for (int i = 0; i < 4; i++) {
            out.putShort((short) width).putShort((short) height);
        }
        out.putFloat(1); // viewZScale
        out.putFloat(this.frameMs);
        out.putFloat(DENOISING_RANGE);
        out.putFloat(DISOCCLUSION_THRESHOLD).putFloat(DISOCCLUSION_THRESHOLD_ALTERNATE);
        out.putFloat(NO_MATERIAL_ID).putFloat(NO_MATERIAL_ID).putFloat(NO_MATERIAL_ID);
        out.putFloat(STRAND_THICKNESS);
        out.putFloat(0); // splitScreen
        out.putShort(NO_PRINTF).putShort(NO_PRINTF);
        out.putFloat(0); // debug
        out.putInt(0).putInt(0).putInt(0).putInt(0); // inputRectOrigin, outputRectOrigin
        out.putInt(this.index);
        out.put((byte) (this.restarts ? ACCUMULATION_CLEAR_AND_RESTART : ACCUMULATION_CONTINUE));
        out.put((byte) 0); // isMotionVectorInWorldSpace
        out.put((byte) (this.hasConfidence ? 1 : 0)); // isHistoryConfidenceAvailable
        out.put((byte) (this.hasTolerance ? 1 : 0)); // isDisocclusionThresholdMixAvailable
        out.put((byte) 0); // enableValidation

        // The last bytes pad it.
        if (out.position() != SIZE_BYTES - 3) {
            throw new IllegalStateException("CommonSettings ends at " + out.position());
        }
        return segment;
    }
}
