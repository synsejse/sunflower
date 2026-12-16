package com.synsenetwork.sunflower.client.nrd;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * How SIGMA denoises a frame's shadows, {@code nrd::SigmaSettings}.
 *
 * @param historyFrames how many frames to average at most, up to {@link #MAX_HISTORY_FRAMES}
 */
public record NrdSigmaSettings(int historyFrames) implements NrdSettings {
    public static final int MAX_HISTORY_FRAMES = 7;
    private static final int SIZE_BYTES = 24;

    /** Member by member, in the order of the struct. */
    @Override
    public MemorySegment write(Arena arena) {
        MemorySegment segment = arena.allocate(SIZE_BYTES, Float.BYTES);
        ByteBuffer out = segment.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);

        // lightDirection. SIGMA_USE_SCREEN_SPACE_SAMPLING makes its shaders ignore it.
        out.putFloat(0).putFloat(0).putFloat(0);
        out.putFloat(0.02f); // planeDistanceSensitivity, NRD's default
        out.putInt(this.historyFrames);
        out.putInt(0); // checkerboardMode, a byte, and padding
        return segment;
    }
}
