package com.synsenetwork.sunflower.client.render.frame;

/**
 * The size of the HDR picture, including the margin for the frame warp.
 *
 * @param unusedX pixels on each side that need no camera rays, at tracing resolution
 * @param unusedY the same at the top and bottom
 * @param upscaled whether an upscaler makes it from what was traced, which may be smaller
 */
public record PictureSettings(int width, int height, int unusedX, int unusedY, boolean upscaled) {
}
