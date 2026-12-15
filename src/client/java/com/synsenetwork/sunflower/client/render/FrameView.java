package com.synsenetwork.sunflower.client.render;

/**
 * What the CPU side of later passes has to know about the frame that {@link FrameUniforms} describes to the shaders.
 *
 * @param emissiveLights whether emissive blocks light surfaces directly
 * @param traceIndirect  whether any light but the sun's is traced
 */
record FrameView(boolean emissiveLights, boolean traceIndirect) {
}
