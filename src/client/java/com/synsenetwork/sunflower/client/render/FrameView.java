package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.scene.Wind;

/**
 * What the CPU side of later passes has to know about the frame that {@link FrameUniforms} describes to the shaders.
 *
 * @param camera         where it is seen from
 * @param emissiveLights whether emissive blocks light surfaces directly
 * @param traceIndirect  whether any light but the sun's is traced
 * @param volumetrics    whether anything in the air gives or scatters light
 * @param wind           what moves the foliage
 */
record FrameView(CameraView camera, boolean emissiveLights, boolean traceIndirect, boolean volumetrics,
                 Wind wind) {
}
