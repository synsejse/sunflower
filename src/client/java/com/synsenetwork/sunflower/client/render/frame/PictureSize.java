package com.synsenetwork.sunflower.client.render.frame;

/**
 * How large the finished picture of a frame is, before the frame warp cuts its middle out.
 *
 * @param upscaled whether an upscaler makes it from what was traced, which may be smaller
 */
public record PictureSize(int width, int height, boolean upscaled) {
}
