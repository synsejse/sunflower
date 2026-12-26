package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.config.DebugView;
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
 * @param lightPaths       how many paths look for the diffuse light of each pixel, 1 also if there is no such light
 * @param lightBounces     how many surfaces each of them follows the light over, {@code frame.lightBounces}
 * @param restirPt         whether surfaces share what those paths find, by ReSTIR PT, and mirror it if they are rough
 * @param layerLight       whether rays look for the light on water, glass and the like
 * @param mirrorLight      the same for what those mirror
 * @param denoisesDiffuse  whether {@code FrameDenoisers} should smooth {@code Target.DIFFUSE}
 * @param denoisesSpecular the same for {@code Target.SPECULAR}
 * @param lightChanges     whether {@code Target.LIGHT_CONFIDENCE} tells the denoiser where to forget the past
 * @param softSunShadow    whether {@code Target.SUN_SHADOW} needs it to, as each ray goes to another part of the sun
 * @param waterWaves       whether a ray can turn at water and needs a refraction image
 * @param waterCaustics    whether shadow rays bend at the surface of water and look up the light that waves bundle,
 *                         which {@code Caustics} draws
 * @param coloredLightFog  whether emissive light needs its own air grid
 * @param airGrid          whether the air samples light from the grid
 * @param volumetrics      whether anything in the air gives or scatters light
 * @param endBeams         whether that includes the beams of the End, which mirrors show too
 * @param clouds           whether {@code composite_pass.slang} reads {@code Target.CLOUDS}
 * @param hasHistory       whether screen-space passes can reuse the previous view
 * @param newMedium        whether the camera has just gone into or out of water, lava, or powder snow, so that the same
 *                         surfaces make quite another picture
 * @param rainPuddles      whether the ground may be wet from the rain, which only then is looked for
 * @param wind             what moves the foliage
 * @param jitter           how far off the middle of their pixels the camera rays go, in pixels
 * @param antiAliases      whether {@code TemporalAntiAliasingPass} averages the frames. The jitter is for that, or for
 *                         an upscaler or a long exposure in its place.
 * @param reconstructed    whether the upscaler makes the picture from light as it was traced
 * @param photo            what it adds to a long exposure of the photo mode, {@code null} if it doesn't
 * @param frameMs          elapsed time for NRD and the vendors, capped after a pause
 * @param smoothedFps      traced frames per second for NRD and the air grid
 */
public record FrameView(CameraView camera, PictureSettings picture, boolean emissiveLights, boolean diffuseLight,
                        boolean specularLight, boolean smoothRelief, int lightPaths, int lightBounces,
                        boolean restirPt, boolean layerLight, boolean mirrorLight, boolean denoisesDiffuse,
                        boolean denoisesSpecular, boolean lightChanges, boolean softSunShadow, boolean waterWaves,
                        boolean waterCaustics, boolean coloredLightFog, boolean airGrid, boolean volumetrics,
                        boolean endBeams, boolean clouds, boolean hasHistory, boolean newMedium, boolean rainPuddles,
                        FoliageWind wind, Vector2fc jitter, boolean antiAliases, boolean reconstructed,
                        @Nullable PhotoSample photo, float frameMs, float smoothedFps) {
    /** See {@link PhotoSample#isRaw}. */
    public boolean isRaw() {
        return this.photo != null && this.photo.isRaw();
    }

    /** How much larger than usual post-processing makes the picture, each way. */
    public int pictureScale() {
        return this.photo != null && this.photo.takesPhoto() ? this.photo.photoScale() : 1;
    }

    /** Whether {@code reconstruction_guides_pass.slang} has to say what lies behind the noise. */
    public boolean needsGuides() {
        return this.reconstructed || this.picture.debugView() == DebugView.RECONSTRUCTION_GUIDES;
    }
}
