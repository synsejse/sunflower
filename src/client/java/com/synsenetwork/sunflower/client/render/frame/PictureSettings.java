package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.config.DebugView;

/**
 * How the settings and the size of the window have a frame made. Two frames can only be compared pixel by pixel, and
 * one can only add to what the other has left behind, if these are the same for both.
 *
 * @param tracedWidth   of what the camera rays go through
 * @param tracedHeight  the same
 * @param width         of the picture made from that, with the margin for the frame warp
 * @param height        the same
 * @param upscaled      whether an upscaler makes it from what was traced, which may be smaller
 * @param reconstructed whether that upscaler smooths the light too, see {@code Upscaling.denoises}
 * @param warps         whether the frame warp may turn it, for which the previous picture is kept
 * @param debugView     the buffer that is shown in its place, see {@link DebugView#bufferView}
 */
public record PictureSettings(int tracedWidth, int tracedHeight, int width, int height, boolean upscaled,
                              boolean reconstructed, boolean warps, DebugView debugView) {
    /** Whether it is the finished picture, and not the exact values of a buffer. */
    public boolean isFinished() {
        return this.debugView == DebugView.NONE;
    }
}
