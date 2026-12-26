package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.environment.Atmosphere;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import com.synsenetwork.sunflower.client.render.environment.Wakes;
import com.synsenetwork.sunflower.client.render.photo.PhotoSample;
import com.synsenetwork.sunflower.client.scene.light.LightGrid;
import com.synsenetwork.sunflower.client.scene.light.LightGridBuilder;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector2f;
import org.joml.Vector2fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

/**
 * Per-frame uniform buffers mirrored by {@code Frame} in {@code frame.slang}, and the previous frame's view.
 * {@code DynamicScene} remembers the previous camera position too; both take it from the same render state once per
 * traced frame, so {@link #resetHistory} and {@code DynamicScene.clear} must go together.
 */
public final class FrameUniforms implements AutoCloseable {
    /** {@code Feature} in {@code frame.slang}, in the same order. None of the 32 bits is free. */
    private enum Feature {
        HISTORY, SUN_SHADOWS, DIFFUSE_GI, SPECULAR_REFLECTIONS, EMISSIVE_LIGHTS,
        ENTITY_LIGHTS, DISTANT_LIGHT_BOKEH, FOG, VOLUMETRIC_LIGHT, LIGHTSHAFT_SMOKE, COLORED_LIGHT_FOG, CLOUDS,
        CLOUD_SHADOWS, STARS, NIGHT_NEBULAE, AURORA, WATER_WAVES, WATER_CAUSTICS, WATER_FOAM, FANCY_GLASS,
        TRANSLUCENT_LIGHT, FOLIAGE_SUBSURFACE, INTEGRATED_PBR, GLOWING_ORES, TEXTURE_RELIEF, RAIN_PUDDLES,
        SPECIAL_PORTALS, PORTAL_EDGE_EFFECT, SMOOTH_RELIEF, RESTIR_PT,
        RAW_LIGHT, LONG_EXPOSURE;

        int bitIf(boolean isOn) {
            return isOn ? 1 << this.ordinal() : 0;
        }
    }

    /** {@code Kept} in {@code frame.slang}, in the same order. */
    private enum Kept {
        VOLUMETRICS, PICTURE, CLOUDS, LIGHT_CONFIDENCE, DI_RESERVOIRS, PT_RESERVOIRS, LIGHT_GRID, HELD_LIGHT, MOD_SKY;

        int bitIf(boolean isKept) {
            return isKept ? 1 << this.ordinal() : 0;
        }
    }

    /** Of {@code Frame} in {@code common/frame.slang}. */
    private static final int SIZE_BYTES = 704;
    /** After as many frames, the camera rays go through the same points of the pixels again. */
    private static final int JITTER_FRAMES = 16;
    /** The same for an upscaler that leaves the size as it is. FSR asks for as many more as it adds pixels. */
    private static final int UPSCALER_JITTER_FRAMES = 8;
    /** Ray Reconstruction wants at least as many, whatever the sizes. */
    private static final int MIN_RECONSTRUCTION_JITTER_FRAMES = 32;

    private static final Vector3fc NO_RADIANCE = new Vector3f();
    /**
     * The ground dries without ever getting to nothing. Below this, {@code addPuddle} in wet_puddles.slang changes
     * colors by less than a thousandth, which no image of the G-buffer can hold.
     */
    private static final float DRY_WETNESS = 1 / 256F;
    /**
     * How many paths look for the diffuse light of each pixel in raw frames, whatever the setting says. Fog and glass
     * are not mixed with light in linear terms, so what is noisy behind them gets too dark.
     */
    private static final int RAW_LIGHT_PATHS = 4;
    /** Over how many surfaces they follow it at least. Hardly any light goes on over more. */
    private static final int MIN_RAW_LIGHT_BOUNCES = 4;

    private static final float NS_PER_MS = 1_000_000;
    private static final float MS_PER_SECOND = 1000;
    private static final float INITIAL_FRAME_MS = MS_PER_SECOND / 60;
    /** Keeps a pause from counting as one very long frame, which would take seconds to smooth out again. */
    private static final float MAX_FRAME_MS = 100;
    private static final float SMOOTHING_SECONDS = 0.2f;

    /**
     * A frame as the next one has to know it, to tell what of it still holds.
     *
     * @param medium            what the camera is in
     * @param cloudAltitude     of the clouds, if there are any
     * @param smoothVolumetrics whether the light in the air is averaged over time
     */
    private record PastFrame(FrameView view, FogType medium, int cloudAltitude, boolean smoothVolumetrics) {
    }

    private final LightGrid lights;
    private final Wakes wakes;
    private final ModSky modSky;
    private final Atmosphere atmosphere = new Atmosphere();
    private final FrameBuffers buffers;
    /** {@code null} until a frame has been written since the last reset. */
    private @Nullable PastFrame previous;
    private int frameIndex;
    private long lastFrameNs;
    private float smoothedFrameMs = INITIAL_FRAME_MS;
    private boolean closed;

    public FrameUniforms(SunflowerVulkanContext ctx, LightGrid lights, Wakes wakes, ModSky modSky) {
        this.lights = lights;
        this.wakes = wakes;
        this.modSky = modSky;
        this.buffers = new FrameBuffers(ctx, "frame uniforms", SIZE_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
    }

    public SunflowerBuffer buffer(int frame) {
        return this.buffers.get(frame);
    }

    public Atmosphere atmosphere() {
        return this.atmosphere;
    }

    /** Makes the next frame its own predecessor, as after a change of world. */
    public void resetHistory() {
        this.previous = null;
        this.lastFrameNs = 0;
        this.smoothedFrameMs = INITIAL_FRAME_MS;
        this.atmosphere.reset();
    }

    /**
     * @param camera      where the frame is traced from, which may be ahead of vanilla's camera
     * @param pixelSpread how much wider a pixel gets per block of distance
     * @param picture     what the frame is made into
     * @param exposure    what the finished picture multiplies all light by
     * @param photo       {@link FrameView#photo}
     * @param unusedX     pixels on each side that need no camera rays, at tracing resolution
     * @param unusedY     the same at the top and bottom
     * @param renderDistanceBlocks how far the scene reaches, distant terrain included, which fog follows
     * @param hasDenoiser whether noisy light and shadows can be smoothed
     */
    public FrameView write(int frame, CameraView camera, float pixelSpread, LevelRenderState state,
                           PictureSettings picture, float exposure, @Nullable PhotoSample photo, int unusedX,
                           int unusedY, int renderDistanceBlocks, boolean hasDenoiser) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        CameraRenderState vanilla = state.cameraRenderState;

        this.frameIndex++;
        this.atmosphere.beginFrame(state, camera.camera());
        FrameView view = this.viewOf(camera, state, picture, photo, config, hasDenoiser);
        PastFrame now = new PastFrame(
                view, vanilla.fogType, config.cloudAltitude, view.airGrid() && config.denoiseVolumetrics);
        // Motion goes on from the previous camera even when the pictures can't be compared.
        PastFrame before = this.previous != null ? this.previous : now;
        CameraView previousCamera = before.view().camera();
        this.previous = now;

        Std140Writer out = new Std140Writer(this.buffers.get(frame).mapped());
        out.put(camera.worldToClip()).put(camera.clipToWorld()).put(previousCamera.worldToClip());
        out.put(vanilla.pos.subtract(previousCamera.camera())).put(pixelSpread);
        out.put(camera.eye()).put(this.frameIndex);
        out.put(camera.forward()).put(this.features(view, state, config));
        out.put(previousCamera.eye()).put(picture.debugView().ordinal());
        out.put(previousCamera.forward());
        out.put(picture.tracedWidth(), picture.tracedHeight())
                .put(exposure)
                .put(config.defaultRoughness)
                .put(config.sunIntensity)
                .put(config.ambientIntensity)
                .put(config.blockLightIntensity)
                .put(config.volumetricIntensity);

        this.writeLights(out, view, vanilla.pos);
        out.put((float) config.cloudAltitude);

        this.atmosphere.write(out, state, camera, renderDistanceBlocks, this.hasVolumetricLight(config));

        out.put(view.jitter().x() / picture.tracedWidth(), view.jitter().y() / picture.tracedHeight());
        out.put(view.softSunShadow() ? (float) Math.tan(Math.toRadians(config.sunDiameter / 2)) : 0);
        out.put(this.kept(now, before));
        int pictureScale = view.pictureScale();
        out.put(picture.width() * pictureScale, picture.height() * pictureScale)
                .put(view.lightBounces()).put(view.smoothedFps());
        int shownHeight = photo != null ? picture.height() * photo.photoScale() : picture.height();
        out.put(unusedX, unusedY).put(view.lightPaths()).put(pixelSpread * picture.tracedHeight() / shownHeight);
        out.put(this.wakes.center(vanilla.pos)).put(config.lavaCrust ? 1 : 0);
        out.put(this.atmosphere.waterColor(state)).put(this.atmosphere.endLightGrey()).alignToStruct();
        if (out.position() != SIZE_BYTES) {
            throw new IllegalStateException("Frame is " + out.position() + " bytes instead of " + SIZE_BYTES);
        }
        return view;
    }

    /** What the settings and the world make of a frame, after {@link Atmosphere#beginFrame}. */
    private FrameView viewOf(CameraView camera, LevelRenderState state, PictureSettings picture,
                             @Nullable PhotoSample photo, SunflowerConfig config, boolean hasDenoiser) {
        Skybox skybox = state.skyRenderState.skybox;
        // Vanilla's block light has to do until the grid of a new world is ready.
        boolean emissiveLights = config.emissiveLights && this.lights.origin() != null;
        boolean volumetricLight = this.hasVolumetricLight(config);
        boolean coloredLightFog = config.coloredLightFog && config.volumetricIntensity > 0 && emissiveLights;
        // The Nether's storm comes from noise alone. Only its colored fog samples the grid.
        boolean airGrid = coloredLightFog || volumetricLight && skybox != Skybox.NONE;

        boolean diffuseLight = emissiveLights || config.diffuseGi;
        boolean specularLight = emissiveLights || config.specularReflections;
        boolean isRaw = photo != null && photo.isRaw();
        boolean reconstructed = picture.reconstructed() && photo == null;
        boolean denoisesDiffuse = diffuseLight && config.denoiseDiffuse && !isRaw && !reconstructed;
        boolean smoothRelief = config.smoothRelief && config.textureRelief && config.integratedPbr
                && denoisesDiffuse && hasDenoiser;
        boolean denoisesSpecular = specularLight && config.denoiseSpecular && !isRaw && !reconstructed;
        int lightPaths = !config.diffuseGi ? 1
                : isRaw ? RAW_LIGHT_PATHS : Math.clamp(config.lightPaths, 1, SunflowerConfig.MAX_LIGHT_PATHS);
        int lightBounces = Math.clamp(
                config.lightBounces, isRaw ? MIN_RAW_LIGHT_BOUNCES : 1, SunflowerConfig.MAX_LIGHT_BOUNCES);
        boolean lightChanges = emissiveLights && hasDenoiser && (denoisesDiffuse || denoisesSpecular);
        boolean softSunShadow = config.softSunShadows && config.sunShadows && config.sunDiameter > 0
                && (hasDenoiser || reconstructed);
        boolean waterCaustics = config.waterCaustics && config.sunShadows && skybox != Skybox.NONE;
        boolean rainPuddles = config.rainPuddles && skybox == Skybox.OVERWORLD
                && this.atmosphere.wetness() > DRY_WETNESS;

        // Debug views show exact values, each from the middle of its pixel. An upscaler smooths the edges itself, and
        // so does a long exposure.
        boolean antiAliases = config.taa && picture.isFinished() && !picture.upscaled() && photo == null;
        float enlargement = (float) picture.width() / picture.tracedWidth();
        int jitterFrames = picture.upscaled()
                ? Math.round(UPSCALER_JITTER_FRAMES * enlargement * enlargement)
                : JITTER_FRAMES;
        if (reconstructed) {
            jitterFrames = Math.max(jitterFrames, MIN_RECONSTRUCTION_JITTER_FRAMES);
        }
        Vector2fc jitter = photo != null ? photo.jitter()
                : antiAliases || picture.upscaled() ? this.jitter(jitterFrames) : new Vector2f();
        float frameMs = this.frameMs();

        return new FrameView(camera, picture, emissiveLights, diffuseLight, specularLight, smoothRelief,
                lightPaths, lightBounces, config.diffuseGi && config.restirPt && !isRaw, config.translucentLight,
                config.translucentLight && config.specularReflections, denoisesDiffuse, denoisesSpecular,
                lightChanges, softSunShadow, config.waterWaves, waterCaustics, coloredLightFog, airGrid,
                volumetricLight || coloredLightFog, volumetricLight && skybox == Skybox.END,
                config.clouds && skybox == Skybox.OVERWORLD, this.canCompare(camera, picture),
                this.isInNewMedium(state), rainPuddles, this.atmosphere.wind(state, config), jitter, antiAliases,
                reconstructed, photo, frameMs, MS_PER_SECOND / this.smoothedFrameMs);
    }

    private boolean hasVolumetricLight(SunflowerConfig config) {
        return config.volumetricLight && config.volumetricIntensity > 0;
    }

    /** Whether passes can find what they see in the previous picture. */
    private boolean canCompare(CameraView camera, PictureSettings picture) {
        if (this.previous == null || this.atmosphere.timeJumped()) {
            return false;
        }

        CameraView before = this.previous.view().camera();
        return picture.equals(this.previous.view().picture())
                && camera.camera().closerThan(before.camera(), Atmosphere.TELEPORT_BLOCKS)
                && camera.forward().dot(before.forward()) > 0;
    }

    private boolean isInNewMedium(LevelRenderState state) {
        return this.previous != null && state.cameraRenderState.fogType != this.previous.medium();
    }

    private int features(FrameView view, LevelRenderState state, SunflowerConfig config) {
        return Feature.HISTORY.bitIf(view.hasHistory())
                | Feature.SUN_SHADOWS.bitIf(config.sunShadows)
                | Feature.DIFFUSE_GI.bitIf(config.diffuseGi)
                | Feature.SPECULAR_REFLECTIONS.bitIf(config.specularReflections)
                | Feature.EMISSIVE_LIGHTS.bitIf(view.emissiveLights())
                | Feature.ENTITY_LIGHTS.bitIf(config.entityDynamicLights)
                | Feature.DISTANT_LIGHT_BOKEH.bitIf(config.distantLightBokeh)
                | Feature.FOG.bitIf(config.fog)
                | Feature.VOLUMETRIC_LIGHT.bitIf(this.hasVolumetricLight(config))
                | Feature.LIGHTSHAFT_SMOKE.bitIf(config.lightshaftSmoke)
                | Feature.COLORED_LIGHT_FOG.bitIf(view.coloredLightFog())
                | Feature.CLOUDS.bitIf(view.clouds())
                | Feature.CLOUD_SHADOWS.bitIf(view.clouds() && config.cloudShadows)
                | Feature.STARS.bitIf(config.stars)
                | Feature.NIGHT_NEBULAE.bitIf(config.nightNebulae)
                | Feature.AURORA.bitIf(config.aurora)
                | Feature.WATER_WAVES.bitIf(config.waterWaves)
                | Feature.WATER_CAUSTICS.bitIf(view.waterCaustics())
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
                | Feature.SMOOTH_RELIEF.bitIf(view.smoothRelief())
                | Feature.RESTIR_PT.bitIf(view.restirPt())
                | Feature.RAW_LIGHT.bitIf(view.isRaw() || view.reconstructed())
                | Feature.LONG_EXPOSURE.bitIf(view.isRaw());
    }

    /** What of the previous frame still holds: what both have, and have made the same way. */
    private int kept(PastFrame now, PastFrame before) {
        // Drawn all around the camera again whenever it was gone, so it doesn't depend on the last frame.
        int modSky = Kept.MOD_SKY.bitIf(this.modSky.isShown());
        FrameView view = now.view();
        if (!view.hasHistory()) {
            return modSky;
        }

        FrameView last = before.view();
        boolean volumetrics = now.smoothVolumetrics() && before.smoothVolumetrics()
                && view.coloredLightFog() == last.coloredLightFog();
        // Under water, the sky that clouds fade into is too bright until composite_pass.slang dims it, so their average
        // would show as a pale ghost above the surface.
        boolean clouds = view.clouds() && last.clouds() && now.cloudAltitude() == before.cloudAltitude()
                && !view.newMedium();
        return Kept.VOLUMETRICS.bitIf(volumetrics)
                | Kept.PICTURE.bitIf(view.antiAliases() && last.antiAliases() && !view.newMedium())
                | Kept.CLOUDS.bitIf(clouds)
                | Kept.LIGHT_CONFIDENCE.bitIf(view.lightChanges() && last.lightChanges())
                | Kept.DI_RESERVOIRS.bitIf(view.emissiveLights() && last.emissiveLights() && !view.isRaw())
                | Kept.PT_RESERVOIRS.bitIf(view.restirPt() && last.restirPt())
                | Kept.LIGHT_GRID.bitIf(!this.lights.replaced())
                | Kept.HELD_LIGHT.bitIf(!this.lights.newHeldLight())
                | modSky;
    }

    /** From {@code lightGridOrigin} to {@code heldLightRadiance}. */
    private void writeLights(Std140Writer out, FrameView view, Vec3 camera) {
        if (!view.emissiveLights()) {
            out.put(Vec3.ZERO).put(0);
            out.put(Vec3.ZERO).put(0F);
            out.put(NO_RADIANCE);
            return;
        }

        BlockPos gridOrigin = this.lights.origin();
        out.put(Vec3.atLowerCornerOf(gridOrigin).subtract(camera)).put(LightGridBuilder.blockKey(gridOrigin));
        LightGrid.HeldLight held = this.lights.heldLight();
        out.put(held != null ? held.position().subtract(camera) : Vec3.ZERO).put(held != null ? held.range() : 0F);
        out.put(held != null ? held.radiance() : NO_RADIANCE);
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
        this.buffers.close();
    }
}
