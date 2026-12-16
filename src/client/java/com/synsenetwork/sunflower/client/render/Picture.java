package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.vk.VkImageAlloc;

/**
 * A finished frame, before vanilla draws on it.
 *
 * @param color as the display shows it
 * @param depth reverse-Z depth of the same size, 0 in the sky
 * @param view  where it is seen from
 */
record Picture(VkImageAlloc color, VkImageAlloc depth, CameraView view) {
}
