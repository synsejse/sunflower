package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.scene.Wind;

/**
 * What the CPU side of later passes has to know about the frame that {@link FrameUniforms} describes to the shaders.
 *
 * @param camera         where it is seen from
 * @param emissiveLights whether emissive blocks light surfaces directly
 * @param diffuseLight   whether {@code composite.slang} reads {@code Target.DIFFUSE}
 * @param specularLight  whether it reads {@code Target.SPECULAR}
 * @param radianceCache  whether indirect light comes from and goes to the {@link RadianceCache}
 * @param restirGi       whether {@code restir_gi_spatial.slang} finishes {@code Target.DIFFUSE}
 * @param denoisesDiffuse  whether {@link LightDenoiser} should smooth {@code Target.DIFFUSE}
 * @param denoisesSpecular the same for {@code Target.SPECULAR}
 * @param volumetrics    whether anything in the air gives or scatters light
 * @param clouds         whether {@code composite.slang} reads {@code Target.CLOUDS}
 * @param timeJumped     whether light from previous frames belongs to another time of day
 * @param wind           what moves the foliage
 */
record FrameView(CameraView camera, boolean emissiveLights, boolean diffuseLight, boolean specularLight,
                 boolean radianceCache, boolean restirGi, boolean denoisesDiffuse, boolean denoisesSpecular,
                 boolean volumetrics, boolean clouds, boolean timeJumped, Wind wind) {
}
