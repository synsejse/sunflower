package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.render.photo.PhotoSample;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageWind;
import org.joml.Vector2fc;
import org.jspecify.annotations.Nullable;

/**
 * What the CPU side of later passes has to know about the frame that {@link FrameUniforms} describes to the shaders.
 *
 * @param camera           where it is seen from
 * @param picture          what it is made into
 * @param emissiveLights   whether emissive blocks light surfaces directly
 * @param diffuseLight     whether {@code composite_pass.slang} reads {@code Target.DIFFUSE}
 * @param specularLight    whether it reads {@code Target.SPECULAR}
 * @param smoothRelief     whether it shades the relief of textures itself, from {@code Target.DIFFUSE_DIRECTION}
 * @param indirectRays     how many rays look for the diffuse light of each pixel, 1 also if there is no such light
 * @param restirPt         whether surfaces share what those rays find, by ReSTIR PT, and mirror it if they are rough
 * @param layerLight       whether rays look for the light on water, glass and the like
 * @param mirrorLight      the same for what those mirror
 * @param denoisesDiffuse  whether {@code FrameDenoisers} should smooth {@code Target.DIFFUSE}
 * @param denoisesSpecular the same for {@code Target.SPECULAR}
 * @param lightChanges     whether {@code Target.LIGHT_CONFIDENCE} tells the denoiser where to forget the past
 * @param softSunShadow    whether {@code Target.SUN_SHADOW} needs it to, as each ray goes to another part of the sun
 * @param waterWaves       whether a ray can turn at water and needs a refraction image
 * @param coloredLightFog  whether emissive light needs its own air grid
 * @param airGrid          whether the air samples light from the grid
 * @param volumetrics      whether anything in the air gives or scatters light
 * @param clouds           whether {@code composite_pass.slang} reads {@code Target.CLOUDS}
 * @param hasHistory       whether screen-space passes can reuse the previous view
 * @param timeJumped       whether light from previous frames belongs to another time of day
 * @param rainPuddles      whether rain may leave puddles on the ground, which only then are looked for
 * @param cachePathSpacing how many pixels in each direction share one path that finds light for the
 *                         {@code RadianceCache}, {@code frame.cachePathSpacing}
 * @param wind             what moves the foliage
 * @param jitter           how far off the middle of their pixels the camera rays go, in pixels
 * @param antiAliases      whether {@code TemporalAntiAliasingPass} averages the frames. The jitter is for that, or for
 *                         an upscaler or a long exposure in its place.
 * @param photo            what it adds to a long exposure of the photo mode, {@code null} if it doesn't
 * @param frameMs          elapsed time for NRD and the vendors, capped after a pause
 * @param smoothedFps      traced frames per second for NRD and the air grid
 */
public record FrameView(CameraView camera, PictureSettings picture, boolean emissiveLights, boolean diffuseLight,
                        boolean specularLight, boolean smoothRelief, int indirectRays, boolean restirPt,
                        boolean layerLight, boolean mirrorLight, boolean denoisesDiffuse, boolean denoisesSpecular,
                        boolean lightChanges, boolean softSunShadow, boolean waterWaves, boolean coloredLightFog,
                        boolean airGrid, boolean volumetrics, boolean clouds, boolean hasHistory, boolean timeJumped,
                        boolean rainPuddles, int cachePathSpacing, FoliageWind wind, Vector2fc jitter,
                        boolean antiAliases, @Nullable PhotoSample photo, float frameMs, float smoothedFps) {
    /** See {@link PhotoSample#isRaw}. */
    public boolean isRaw() {
        return this.photo != null && this.photo.isRaw();
    }
}
