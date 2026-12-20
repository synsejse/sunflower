package com.synsenetwork.sunflower.client.render.warp;

import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;

/**
 * A picture before display mapping, with its camera and depth.
 *
 * @param color exposed HDR in gamma space, or the 8-bit view of a debug buffer
 * @param depth reverse-Z depth, 0 in the sky. Smaller than the color if that was upscaled.
 * @param view  where it is seen from
 */
public record TracedPicture(SunflowerImage color, SunflowerImage depth, CameraView view) {
}
