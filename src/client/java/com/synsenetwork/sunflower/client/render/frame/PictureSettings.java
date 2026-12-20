package com.synsenetwork.sunflower.client.render.frame;

/**
 * The size of the HDR picture, including the margin for the frame warp.
 *
 * @param upscaled whether an upscaler makes it from what was traced, which may be smaller
 */
public record PictureSettings(int width, int height, boolean upscaled) {
}
