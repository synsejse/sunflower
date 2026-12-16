package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.LightGrid;
import com.synsenetwork.sunflower.client.scene.LightGridBuilder;
import com.synsenetwork.sunflower.client.scene.Wind;
import com.synsenetwork.sunflower.client.vk.Std140Writer;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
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
final class FrameUniforms implements AutoCloseable {
    /** {@code Feature} in {@code frame.slang}, in the same order. */
    private enum Feature {
        HISTORY, RESERVOIR_HISTORY, GI_RESERVOIR_HISTORY, CLOUD_HISTORY, SUN_SHADOWS, DIFFUSE_GI, RADIANCE_CACHE,
        RESTIR_GI, SPECULAR_REFLECTIONS, EMISSIVE_LIGHTS, ENTITY_LIGHTS, DISTANT_LIGHT_BOKEH, FOG, VOLUMETRIC_LIGHT,
        LIGHTSHAFT_SMOKE, COLORED_LIGHT_FOG, CLOUDS, CLOUD_SHADOWS, STARS, NIGHT_NEBULAE, AURORA, WATER_WAVES,
        WATER_CAUSTICS, WATER_FOAM, FANCY_GLASS, FOLIAGE_SUBSURFACE, INTEGRATED_PBR, GLOWING_ORES, TEXTURE_RELIEF,
        RAIN_PUDDLES, SPECIAL_PORTALS, PORTAL_EDGE_EFFECT;

        int bitIf(boolean isOn) {
            return isOn ? 1 << this.ordinal() : 0;
        }
    }

    /** Of {@code Frame}. */
    private static final int SIZE_BYTES = 624;

    private static final Vector3fc NO_RADIANCE = new Vector3f();

    private final LightGrid lights;
    private final Atmosphere atmosphere = new Atmosphere();
    private final VkBufferAlloc[] buffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    /** {@code null} until a frame has been written since the last reset. */
    private @Nullable CameraView previousView;
    /** {@code null} together with the view. */
    private @Nullable Wind previousWind;
    private int frameIndex;
    /** Whether the previous frame left reservoirs behind. */
    private boolean hadEmissiveLights;
    /** The same for those of ReSTIR GI. */
    private boolean hadRestirGi;
    /** Of the clouds that the previous frame left behind, {@code null} if there were none. */
    private @Nullable Integer previousCloudAltitude;
    private boolean closed;

    FrameUniforms(VkContext ctx, LightGrid lights) {
        this.lights = lights;
        for (int i = 0; i < this.buffers.length; i++) {
            this.buffers[i] = VkBufferAlloc.hostVisible(
                    ctx, "frame uniforms", SIZE_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    VkBufferAlloc buffer(int frame) {
        return this.buffers[frame];
    }

    /** Makes the next frame its own predecessor, as after a change of world. */
    void resetHistory() {
        this.previousView = null;
        this.previousWind = null;
        this.atmosphere.reset();
    }

    /**
     * @param view         where the frame is traced from, which may be ahead of vanilla's camera
     * @param pixelSpread  how much wider a pixel gets per block of distance
     * @param imagesAreNew whether {@code targets} holds no previous frame. Motion vectors don't depend on the size of
     *                     the images, so they stay valid even then.
     */
    FrameView write(int frame, CameraView view, float pixelSpread, LevelRenderState state, FrameTargets targets,
                    boolean imagesAreNew) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        var camera = state.cameraRenderState;

        CameraView previous = this.previousView != null ? this.previousView : view;
        boolean hasHistory = this.previousView != null && !imagesAreNew;
        this.previousView = view;
        this.frameIndex++;

        // Vanilla's block light has to do until the grid of a new world is ready.
        BlockPos gridOrigin = this.lights.origin();
        boolean emissiveLights = config.emissiveLights && gridOrigin != null;
        boolean radianceCache = config.radianceCache && config.diffuseGi;
        boolean restirGi = config.restirGi && config.diffuseGi;
        boolean volumetricLight = config.volumetricLight && config.volumetricIntensity > 0;
        boolean coloredLightFog = config.coloredLightFog && config.volumetricIntensity > 0 && emissiveLights;
        boolean clouds = config.clouds && state.skyRenderState.skybox == Skybox.OVERWORLD;
        boolean reservoirHistory = hasHistory && emissiveLights && this.hadEmissiveLights;
        this.hadEmissiveLights = emissiveLights;
        boolean giReservoirHistory = hasHistory && restirGi && this.hadRestirGi;
        this.hadRestirGi = restirGi;
        // A teleport may lead to other weather and light.
        boolean cloudHistory = hasHistory && clouds
                && Objects.equals(this.previousCloudAltitude, config.cloudAltitude)
                && view.camera().closerThan(previous.camera(), Atmosphere.TELEPORT_BLOCKS);
        this.previousCloudAltitude = clouds ? config.cloudAltitude : null;
        int features = Feature.HISTORY.bitIf(hasHistory)
                | Feature.RESERVOIR_HISTORY.bitIf(reservoirHistory)
                | Feature.GI_RESERVOIR_HISTORY.bitIf(giReservoirHistory)
                | Feature.CLOUD_HISTORY.bitIf(cloudHistory)
                | Feature.SUN_SHADOWS.bitIf(config.sunShadows)
                | Feature.DIFFUSE_GI.bitIf(config.diffuseGi)
                | Feature.RADIANCE_CACHE.bitIf(radianceCache)
                | Feature.RESTIR_GI.bitIf(restirGi)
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
                | Feature.FOLIAGE_SUBSURFACE.bitIf(config.foliageSubsurface)
                | Feature.INTEGRATED_PBR.bitIf(config.integratedPbr)
                | Feature.GLOWING_ORES.bitIf(config.glowingOres)
                | Feature.TEXTURE_RELIEF.bitIf(config.textureRelief)
                | Feature.RAIN_PUDDLES.bitIf(config.rainPuddles)
                | Feature.SPECIAL_PORTALS.bitIf(config.specialPortals)
                | Feature.PORTAL_EDGE_EFFECT.bitIf(config.portalEdgeEffect);

        var out = new Std140Writer(this.buffers[frame].mapped());
        out.put(view.worldToClip()).put(view.clipToWorld()).put(previous.worldToClip());
        out.put(camera.pos.subtract(previous.camera())).put(pixelSpread);
        out.put(view.eye()).put(this.frameIndex);
        out.put(view.forward()).put(features);
        out.put(previous.eye()).put((config.debugView != null ? config.debugView : DebugView.NONE).ordinal());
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
        var held = emissiveLights ? this.lights.heldLight() : null;
        out.put(held != null ? held.position().subtract(camera.pos) : Vec3.ZERO).put(held != null ? held.range() : 0F);
        out.put(held != null ? held.radiance() : NO_RADIANCE).put((float) config.cloudAltitude);
        BlockPos cameraBlock = BlockPos.containing(camera.pos);
        out.put(Vec3.atLowerCornerOf(cameraBlock).subtract(camera.pos)).put(LightGridBuilder.blockKey(cameraBlock));

        boolean timeJumped = this.atmosphere.write(out, state, view);
        Wind wind = this.atmosphere.wind(state, config);
        (this.previousWind != null ? this.previousWind : wind).write(out);
        this.previousWind = wind;
        if (out.position() != SIZE_BYTES) {
            throw new IllegalStateException("Frame is " + out.position() + " bytes instead of " + SIZE_BYTES);
        }

        boolean diffuseLight = emissiveLights || config.diffuseGi;
        boolean specularLight = emissiveLights || config.specularReflections;
        return new FrameView(view, emissiveLights, diffuseLight, specularLight, radianceCache, restirGi,
                diffuseLight && config.denoiseDiffuse, specularLight && config.denoiseSpecular,
                volumetricLight || coloredLightFog, clouds, timeJumped, wind);
    }

    long sizeBytes() {
        return (long) this.buffers.length * SIZE_BYTES;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        for (VkBufferAlloc buffer : this.buffers) {
            buffer.close();
        }
    }
}
