package com.synsenetwork.sunflower.client.render.frame;

/**
 * The finished picture of a frame, before the frame warp cuts its middle out.
 *
 * @param upscaled whether an upscaler makes it from what was traced, which may be smaller
 * @param headroom peak brightness divided by paper white, or 0 for SDR, as in {@code Frame.headroom}
 */
public record PictureSettings(int width, int height, boolean upscaled, float headroom) {
}
