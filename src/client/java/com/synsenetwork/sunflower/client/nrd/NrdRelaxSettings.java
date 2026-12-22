package com.synsenetwork.sunflower.client.nrd;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * How RELAX denoises a frame, {@code nrd::RelaxSettings}.
 *
 * @param historyFrames     how many frames to average at most, up to {@link #MAX_HISTORY_FRAMES}
 * @param fastHistoryFrames the same for a second average, which pulls the first one along when the light changes
 */
public record NrdRelaxSettings(int historyFrames, int fastHistoryFrames) implements NrdSettings {
    public static final int MAX_HISTORY_FRAMES = 255;
    private static final int SIZE_BYTES = 148;

    /** Member by member, in the order of the struct. What has no reason next to it is NRD's default. */
    @Override
    public MemorySegment write(Arena arena) {
        MemorySegment segment = arena.allocate(SIZE_BYTES, Float.BYTES);
        ByteBuffer out = segment.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);

        out.putFloat(0.3f); // antilagSettings.accelerationAmount
        out.putFloat(4.5f); // antilagSettings.spatialSigmaScale
        out.putFloat(0.5f); // antilagSettings.temporalSigmaScale
        out.putFloat(0.5f); // antilagSettings.resetAmount
        out.putInt(this.historyFrames).putInt(this.historyFrames); // diffuse and specular, as all pairs below
        out.putInt(this.fastHistoryFrames).putInt(this.fastHistoryFrames);
        out.putInt(3); // historyFixFrameNum
        out.putInt(14).putInt(14); // historyFixBasePixelStride, historyFixAlternatePixelStride
        out.putFloat(8); // historyFixEdgeStoppingNormalPower
        out.putFloat(2); // fastHistoryClampingSigmaScale
        // prepassBlurRadius. Diffuse light gets clean enough without it, and it would blur shadows.
        out.putFloat(0).putFloat(50);
        out.putFloat(0.1f); // minHitDistanceWeight
        out.putInt(3); // spatialVarianceEstimationHistoryThreshold
        out.putFloat(2).putFloat(1); // phiLuminance
        // lobeAngleFraction. Wide enough for the slopes of raised textures to share light with the face around them. On
        // their own they are too few pixels to get clean, and flicker as outlines.
        out.putFloat(0.9f);
        out.putFloat(0.15f); // roughnessFraction
        out.putFloat(0); // specularVarianceBoost
        out.putFloat(0.15f); // specularLobeAngleSlack
        out.putInt(5); // atrousIterationNum
        out.putFloat(0).putFloat(0); // minLuminanceWeight
        out.putFloat(0.003f); // depthThreshold
        out.putFloat(0).putFloat(0).putFloat(0); // confidenceDriven...
        out.putFloat(0.5f); // luminanceEdgeStoppingRelaxation
        out.putFloat(0.3f); // normalEdgeStoppingRelaxation
        out.putFloat(1); // roughnessEdgeStoppingRelaxation
        out.putInt(0); // checkerboardMode and hitDistanceReconstructionMode, one byte each, and padding
        out.putFloat(4).putFloat(4); // minMaterial, which needs another encoding of normals
        // enableAntiFirefly. Indoors, most light comes with the few rays that find a window or a bright wall. The
        // filter took those for errors and left rooms up to a quarter darker.
        out.put((byte) 0);
        out.put((byte) 1); // enableRoughnessEdgeStopping

        // The last bytes pad it.
        if (out.position() != SIZE_BYTES - 2) {
            throw new IllegalStateException("RelaxSettings ends at " + out.position());
        }
        return segment;
    }
}
