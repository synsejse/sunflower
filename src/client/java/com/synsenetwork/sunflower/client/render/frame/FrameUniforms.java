package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.LightDenoiser;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.environment.Atmosphere;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageWind;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.light.LightGridBuilder;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

import java.util.Objects;

/**
 * Per-frame uniform buffers mirrored by {@code Frame} in {@code frame.slang}, and the previous frame's view.
 * {@code DynamicScene} remembers the previous camera position too; both take it from the same render state once per
 * traced frame, so {@link #resetHistory} and {@code DynamicScene.clear} must go together.
 */
public final class FrameUniforms implements AutoCloseable {
    /** {@code Feature} in {@code frame.slang}, in the same order. 31 of the 32 bits are in use. */
    private enum Feature {
        HISTORY, SUN_SHADOWS, DIFFUSE_GI, SPECULAR_REFLECTIONS, EMISSIVE_LIGHTS,
        ENTITY_LIGHTS, DISTANT_LIGHT_BOKEH, FOG, VOLUMETRIC_LIGHT, LIGHTSHAFT_SMOKE, COLORED_LIGHT_FOG, CLOUDS,
        CLOUD_SHADOWS, STARS, NIGHT_NEBULAE, AURORA, WATER_WAVES, WATER_CAUSTICS, WATER_FOAM, FANCY_GLASS,
        TRANSLUCENT_LIGHT, FOLIAGE_SUBSURFACE, INTEGRATED_PBR, GLOWING_ORES, TEXTURE_RELIEF, RAIN_PUDDLES,
        SPECIAL_PORTALS, PORTAL_EDGE_EFFECT, NEW_GRID, NEW_HELD_LIGHT, REBLUR_LIGHT;

        int bitIf(boolean isOn) {
            return isOn ? 1 << this.ordinal() : 0;
        }
    }

    /** {@code Kept} in {@code frame.slang}, in the same order. */
    private enum Kept {
        VOLUMETRICS, PICTURE, CLOUDS, LIGHT_CONFIDENCE, RESERVOIRS;

        int bitIf(boolean isKept) {
            return isKept ? 1 << this.ordinal() : 0;
        }
    }

    /** Of {@code Frame} in {@code common/frame.slang}. */
    private static final int SIZE_BYTES = 680;
    /** After as many frames, the camera rays go through the same points of the pixels again. */
    private static final int JITTER_FRAMES = 16;
    /** The same for an upscaler that leaves the size as it is. FSR asks for as many more as it adds pixels. */
    private static final int UPSCALER_JITTER_FRAMES = 8;

    private static final Vector3fc NO_RADIANCE = new Vector3f();
    /**
     * Rain fades out without ever getting to nothing. Below this, {@code addPuddle} in wet_puddles.slang changes colors
     * by less than a thousandth, which no image of the G-buffer can hold.
     */
    private static final float DRY_RAIN_FACTOR = 1 / 256F;
    /**
     * About how many paths find light for the radiance cache in a frame, at whatever size it is traced: the cells lie
     * in the world and don't get smaller with the picture. One for every 5×5 pixels at 2560×1440.
     */
    private static final int CACHE_PATHS = 2560 * 1440 / 25;
    private static final int MIN_CACHE_PATH_SPACING = 2;
    private static final int MAX_CACHE_PATH_SPACING = 8;

    private static final float NS_PER_MS = 1_000_000;
    private static final float MS_PER_SECOND = 1000;
    private static final float INITIAL_FRAME_MS = MS_PER_SECOND / 60;
    /** Keeps a pause from counting as one very long frame, which would take seconds to smooth out again. */
    private static final float MAX_FRAME_MS = 100;
    private static final float SMOOTHING_SECONDS = 0.2f;

    private final LightGrid lights;
    private final Atmosphere atmosphere = new Atmosphere();
    private final SunflowerBuffer[] buffers = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    /** {@code null} until a frame has been written since the last reset. */
    private @Nullable CameraView previousView;
    /** {@code null} together with the view. */
    private @Nullable FoliageWind previousWind;
    private int frameIndex;
    private long lastFrameNs;
    private float smoothedFrameMs = INITIAL_FRAME_MS;
    /** Whether the previous frame left reservoirs behind. */
    private boolean hadEmissiveLights;
    /** Of the clouds that the previous frame left behind, {@code null} if there were none. */
    private @Nullable Integer previousCloudAltitude;
    /** Whether the previous frame left averages over time behind, of what is in the air and of the picture. */
    private boolean hadSmoothVolumetrics;
    private boolean hadColoredLightFog;
    private boolean hadAntiAliasing;
    private boolean wasUpscaled;
    private DebugView previousDebugView = DebugView.NONE;
    /** Whether it left behind where the light of emissive blocks had changed. */
    private boolean hadLightChanges;
    /** What the camera was in on the previous frame. */
    private @Nullable FogType previousFogType;
    private boolean closed;

    public FrameUniforms(SunflowerVulkanContext ctx, LightGrid lights) {
        this.lights = lights;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = SunflowerBuffer.hostVisible(
                    ctx, "frame uniforms", SIZE_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    public SunflowerBuffer buffer(int frame) {
        return this.buffers[frame];
    }

    /** Makes the next frame its own predecessor, as after a change of world. */
    public void resetHistory() {
        this.previousView = null;
        this.lastFrameNs = 0;
        this.smoothedFrameMs = INITIAL_FRAME_MS;
        this.previousWind = null;
        this.atmosphere.reset();
    }

    /**
     * @param view         where the frame is traced from, which may be ahead of vanilla's camera
     * @param pixelSpread  how much wider a pixel gets per block of distance
     * @param debugView    the buffer to show, see {@link DebugView#bufferView}
     * @param picture      what the frame is made into after it has been traced at the size of {@code targets}
     * @param renderDistanceBlocks how far the scene reaches, distant terrain included, which fog follows
     * @param imagesAreNew whether {@code targets} holds no previous frame. Motion vectors don't depend on the size of
     *                     the images, so they stay valid even then.
     * @param hasDenoiser  whether noisy light and shadows can be smoothed
     */
    public FrameView write(int frame, CameraView view, float pixelSpread, LevelRenderState state, FrameTargets targets,
                           DebugView debugView, PictureSettings picture, int renderDistanceBlocks, boolean imagesAreNew,
                           boolean hasDenoiser) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        CameraRenderState camera = state.cameraRenderState;

        CameraView previous = this.previousView != null ? this.previousView : view;
        boolean timeJumped = this.atmosphere.updateSun(state);
        // Keep motion's previous coordinate system even when the picture itself is no longer comparable. The views of
        // a buffer leave the same light behind as each other, but the wireframe leaves none.
        boolean sameOutput = (this.previousDebugView == DebugView.NONE) == (debugView == DebugView.NONE)
                && (this.previousDebugView == DebugView.WIREFRAME) == (debugView == DebugView.WIREFRAME);
        boolean hasHistory = this.previousView != null && !imagesAreNew && !timeJumped
                && view.camera().closerThan(previous.camera(), Atmosphere.TELEPORT_BLOCKS)
                && view.forward().dot(previous.forward()) > 0
                && camera.fogType == this.previousFogType
                && this.wasUpscaled == picture.upscaled() && sameOutput;
        this.previousView = view;
        this.previousFogType = camera.fogType;
        this.wasUpscaled = picture.upscaled();
        this.previousDebugView = debugView;
        this.frameIndex++;

        // Vanilla's block light has to do until the grid of a new world is ready.
        BlockPos gridOrigin = this.lights.origin();
        boolean emissiveLights = config.emissiveLights && gridOrigin != null;
        boolean volumetricLight = config.volumetricLight && config.volumetricIntensity > 0;
        boolean coloredLightFog = config.coloredLightFog && config.volumetricIntensity > 0 && emissiveLights;
        boolean clouds = config.clouds && state.skyRenderState.skybox == Skybox.OVERWORLD;
        boolean reservoirHistory = hasHistory && emissiveLights && this.hadEmissiveLights;
        this.hadEmissiveLights = emissiveLights;
        boolean cloudHistory = hasHistory && clouds && Objects.equals(this.previousCloudAltitude, config.cloudAltitude);
        this.previousCloudAltitude = clouds ? config.cloudAltitude : null;
        boolean diffuseLight = emissiveLights || config.diffuseGi;
        boolean specularLight = emissiveLights || config.specularReflections;
        boolean denoisesDiffuse = diffuseLight && config.denoiseDiffuse;
        boolean denoisesSpecular = specularLight && config.denoiseSpecular;
        boolean denoisesLight = hasDenoiser && (denoisesDiffuse || denoisesSpecular);
        boolean reblurLight = denoisesLight && config.lightDenoiser == LightDenoiser.REBLUR;
        int features = Feature.HISTORY.bitIf(hasHistory)
                | Feature.SUN_SHADOWS.bitIf(config.sunShadows)
                | Feature.DIFFUSE_GI.bitIf(config.diffuseGi)
                | Feature.SPECULAR_REFLECTIONS.bitIf(config.specularReflections)
                | Feature.EMISSIVE_LIGHTS.bitIf(emissiveLights)
                | Feature.ENTITY_LIGHTS.bitIf(config.entityDynamicLights)
                | Feature.DISTANT_LIGHT_BOKEH.bitIf(config.distantLightBokeh)
                | Feature.FOG.bitIf(config.fog)
                | Feature.VOLUMETRIC_LIGHT.bitIf(volumetricLight)
                | Feature.LIGHTSHAFT_SMOKE.bitIf(config.lightshaftSmoke)
                | Feature.COLORED_LIGHT_FOG.bitIf(coloredLightFog)
                | Feature.CLOUDS.bitIf(clouds)
                | Feature.CLOUD_SHADOWS.bitIf(clouds && config.cloudShadows)
                | Feature.STARS.bitIf(config.stars)
                | Feature.NIGHT_NEBULAE.bitIf(config.nightNebulae)
                | Feature.AURORA.bitIf(config.aurora)
                | Feature.WATER_WAVES.bitIf(config.waterWaves)
                | Feature.WATER_CAUSTICS.bitIf(config.waterCaustics)
                | Feature.WATER_FOAM.bitIf(config.waterFoam)
                | Feature.FANCY_GLASS.bitIf(config.fancyGlass)
                | Feature.TRANSLUCENT_LIGHT.bitIf(config.translucentLight)
                | Feature.FOLIAGE_SUBSURFACE.bitIf(config.foliageSubsurface)
                | Feature.INTEGRATED_PBR.bitIf(config.integratedPbr)
                | Feature.GLOWING_ORES.bitIf(config.glowingOres)
                | Feature.TEXTURE_RELIEF.bitIf(config.textureRelief)
                | Feature.RAIN_PUDDLES.bitIf(config.rainPuddles)
                | Feature.SPECIAL_PORTALS.bitIf(config.specialPortals)
                | Feature.PORTAL_EDGE_EFFECT.bitIf(config.portalEdgeEffect)
                | Feature.NEW_GRID.bitIf(this.lights.replaced())
                | Feature.NEW_HELD_LIGHT.bitIf(this.lights.newHeldLight())
                | Feature.REBLUR_LIGHT.bitIf(reblurLight);

        Std140Writer out = new Std140Writer(this.buffers[frame].mapped());
        out.put(view.worldToClip()).put(view.clipToWorld()).put(previous.worldToClip());
        out.put(camera.pos.subtract(previous.camera())).put(pixelSpread);
        out.put(view.eye()).put(this.frameIndex);
        out.put(view.forward()).put(features);
        out.put(previous.eye()).put(debugView.ordinal());
        // Only an edited file can be outside of this range.
        out.put(previous.forward()).put(Math.clamp(config.anisotropicFilter, 1, SunflowerConfig.MAX_ANISOTROPY));
        out.put(targets.width(), targets.height())
                .put(config.exposure)
                .put(config.defaultRoughness)
                .put(config.sunIntensity)
                .put(config.ambientIntensity)
                .put(config.blockLightIntensity)
                .put(config.volumetricIntensity);

        out.put(emissiveLights ? Vec3.atLowerCornerOf(gridOrigin).subtract(camera.pos) : Vec3.ZERO)
                .put(emissiveLights ? LightGridBuilder.blockKey(gridOrigin) : 0);
        LightGrid.HeldLight held = emissiveLights ? this.lights.heldLight() : null;
        out.put(held != null ? held.position().subtract(camera.pos) : Vec3.ZERO).put(held != null ? held.range() : 0F);
        out.put(held != null ? held.radiance() : NO_RADIANCE).put((float) config.cloudAltitude);
        // quarterBlocksAt in radiance_cache.slang unpacks all ten bits of height.
        BlockPos cameraBlock = BlockPos.containing(camera.pos);
        out.put(Vec3.atLowerCornerOf(cameraBlock).subtract(camera.pos))
                .put(cameraBlock.getX() & 0x7FF | (cameraBlock.getZ() & 0x7FF) << 11 | (cameraBlock.getY() & 0x3FF) << 22);

        this.atmosphere.write(out, state, view, renderDistanceBlocks, volumetricLight);
        boolean rainPuddles = config.rainPuddles && state.skyRenderState.skybox == Skybox.OVERWORLD
                && this.atmosphere.rainFactor() > DRY_RAIN_FACTOR;
        FoliageWind wind = this.atmosphere.wind(state, config);
        (this.previousWind != null ? this.previousWind : wind).write(out);
        this.previousWind = wind;

        // Debug views show exact values, each from the middle of its pixel. An upscaler smooths the edges itself.
        boolean antiAliases = config.taa && debugView == DebugView.NONE && !picture.upscaled();
        float enlargement = (float) picture.width() / targets.width();
        int jitterFrames = picture.upscaled()
                ? Math.round(UPSCALER_JITTER_FRAMES * enlargement * enlargement)
                : JITTER_FRAMES;
        Vector2f jitter = antiAliases || picture.upscaled() ? this.jitter(jitterFrames) : new Vector2f();
        out.put(jitter.x / targets.width(), jitter.y / targets.height());
        boolean softSunShadow = config.softSunShadows && config.sunShadows && hasDenoiser && config.sunDiameter > 0;
        out.put(softSunShadow ? (float) Math.tan(Math.toRadians(config.sunDiameter / 2)) : 0);
        boolean volumetrics = volumetricLight || coloredLightFog;
        // The Nether's storm comes from noise alone. Only its colored fog samples the grid.
        boolean airGrid = coloredLightFog || volumetricLight && state.skyRenderState.skybox != Skybox.NONE;
        boolean smoothVolumetrics = airGrid && config.denoiseVolumetrics;
        boolean keepsVolumetrics = hasHistory && smoothVolumetrics && this.hadSmoothVolumetrics
                && coloredLightFog == this.hadColoredLightFog;
        this.hadColoredLightFog = coloredLightFog;
        boolean lightChanges = emissiveLights && denoisesLight;
        out.put(Kept.VOLUMETRICS.bitIf(keepsVolumetrics)
                | Kept.PICTURE.bitIf(hasHistory && antiAliases && this.hadAntiAliasing)
                | Kept.CLOUDS.bitIf(cloudHistory)
                | Kept.LIGHT_CONFIDENCE.bitIf(hasHistory && lightChanges && this.hadLightChanges)
                | Kept.RESERVOIRS.bitIf(reservoirHistory));
        this.hadSmoothVolumetrics = smoothVolumetrics;
        this.hadAntiAliasing = antiAliases;
        this.hadLightChanges = lightChanges;
        int cachePathSpacing = Math.clamp(
                Math.round(Math.sqrt((double) targets.width() * targets.height() / CACHE_PATHS)),
                MIN_CACHE_PATH_SPACING, MAX_CACHE_PATH_SPACING);
        float frameMs = this.frameMs();
        float smoothedFps = MS_PER_SECOND / this.smoothedFrameMs;
        out.put(picture.width(), picture.height()).put(cachePathSpacing).put(smoothedFps);
        out.put(picture.unusedX(), picture.unusedY());
        if (out.position() != SIZE_BYTES) {
            throw new IllegalStateException("Frame is " + out.position() + " bytes instead of " + SIZE_BYTES);
        }

        return new FrameView(view, emissiveLights, diffuseLight, specularLight, config.translucentLight,
                denoisesDiffuse, denoisesSpecular, config.lightDenoiser, lightChanges, softSunShadow,
                config.waterWaves, coloredLightFog, airGrid,
                volumetrics, clouds, hasHistory, timeJumped, rainPuddles, cachePathSpacing, wind, jitter,
                antiAliases, frameMs, smoothedFps);
    }

    /** The milliseconds since the last frame. Also smooths them as {@code NRDSettings.h} recommends. */
    private float frameMs() {
        long now = System.nanoTime();
        float frameMs = this.lastFrameNs == 0 ? INITIAL_FRAME_MS
                : Math.clamp((now - this.lastFrameNs) / NS_PER_MS, 0.1f, MAX_FRAME_MS);
        this.lastFrameNs = now;

        float smoothedFps = MS_PER_SECOND / this.smoothedFrameMs;
        this.smoothedFrameMs += (frameMs - this.smoothedFrameMs) / (1 + smoothedFps * SMOOTHING_SECONDS);
        return frameMs;
    }

    /** Where this frame's camera rays go through each pixel, from its middle: the Halton sequence of 2 and 3. */
    private Vector2f jitter(int frames) {
        int index = this.frameIndex % frames + 1;
        return new Vector2f(this.radicalInverse(index, 2) - 0.5f, this.radicalInverse(index, 3) - 0.5f);
    }

    /** The digits of {@code index} behind the decimal point, the other way round. */
    private float radicalInverse(int index, int base) {
        float result = 0;
        float digitValue = 1;
        for (int rest = index; rest > 0; rest /= base) {
            digitValue /= base;
            result += rest % base * digitValue;
        }
        return result;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        for (SunflowerBuffer buffer : this.buffers) {
            buffer.close();
        }
    }
}
