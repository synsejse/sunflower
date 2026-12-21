package com.synsenetwork.sunflower.client.nrd;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * How REBLUR denoises a frame, {@code nrd::ReblurSettings}. A final temporal pass stabilizes the filtered light.
 *
 * @param historyFrames     how many frames to average at most, up to {@link #MAX_HISTORY_FRAMES}
 * @param fastHistoryFrames the same for a second average, which pulls the first one along when the light changes
 */
public record NrdReblurSettings(int historyFrames, int fastHistoryFrames) implements NrdSettings {
    public static final int MAX_HISTORY_FRAMES = 63;
    /**
     * {@code nrd::ReblurHitDistanceParameters}, NRD's defaults, which {@code denoised_light.slang} divides distances by
     * as well. The range in blocks grows with view depth and is longest on smooth surfaces.
     */
    private static final float HIT_DISTANCE_BASE = 3;
    private static final float HIT_DISTANCE_PER_DEPTH = 0.1f;
    private static final float HIT_DISTANCE_SMOOTH_SCALE = 20;
    private static final int SIZE_BYTES = 120;

    /** Member by member, in the order of the struct. What has no reason next to it is NRD's default. */
    @Override
    public MemorySegment write(Arena arena) {
        MemorySegment segment = arena.allocate(SIZE_BYTES, Float.BYTES);
        ByteBuffer out = segment.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);

        out.putFloat(HIT_DISTANCE_BASE).putFloat(HIT_DISTANCE_PER_DEPTH).putFloat(HIT_DISTANCE_SMOOTH_SCALE);
        out.putFloat(2).putFloat(3); // antilagSettings.luminanceSigmaScale, luminanceSensitivity
        out.putFloat(0).putInt(3); // responsiveAccumulationSettings.roughnessThreshold, minAccumulatedFrameNum
        out.putFloat(1).putFloat(0.2f).putFloat(0.8f); // convergenceSettings.s, b, p
        out.putInt(this.historyFrames);
        out.putInt(this.fastHistoryFrames);
        // maxStabilizedFrameNum: the second average, as long as it can be.
        out.putInt(MAX_HISTORY_FRAMES);
        out.putInt(3); // historyFixFrameNum
        out.putInt(14).putInt(14); // historyFixBasePixelStride, historyFixAlternatePixelStride
        out.putFloat(2); // fastHistoryClampingSigmaScale
        // The prepass spreads lamp light across gaps between level surfaces seen at a shallow angle.
        out.putFloat(0).putFloat(50); // diffusePrepassBlurRadius, specularPrepassBlurRadius
        out.putFloat(0.1f); // minHitDistanceWeight
        out.putFloat(1).putFloat(30); // minBlurRadius, maxBlurRadius
        out.putFloat(0.15f); // lobeAngleFraction
        out.putFloat(0.15f); // roughnessFraction
        out.putFloat(0.02f); // planeDistanceSensitivity
        out.putFloat(2); // fireflySuppressorMinRelativeScale
        out.putFloat(4).putFloat(4); // minMaterial, which needs another encoding of normals
        out.put((byte) 0).put((byte) 0); // checkerboardMode, hitDistanceReconstructionMode
        // enableAntiFirefly, off for the reason that NrdRelaxSettings gives.
        out.put((byte) 0);
        out.put((byte) 0); // usePrepassOnlyForSpecularMotionEstimation
        out.put((byte) 0); // returnHistoryLengthInsteadOfOcclusion

        // The last bytes pad it.
        if (out.position() != SIZE_BYTES - 3) {
            throw new IllegalStateException("ReblurSettings ends at " + out.position());
        }
        return segment;
    }
}
