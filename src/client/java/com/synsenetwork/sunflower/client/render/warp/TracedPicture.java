package com.synsenetwork.sunflower.client.render.warp;

import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;

/**
 * A finished frame, before vanilla draws on it.
 *
 * @param color as the display shows it
 * @param depth reverse-Z depth of the same size, 0 in the sky
 * @param view  where it is seen from
 */
public record TracedPicture(SunflowerImage color, SunflowerImage depth, CameraView view) {
}
