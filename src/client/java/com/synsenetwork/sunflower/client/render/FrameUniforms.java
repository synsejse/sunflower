package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.LightGrid;
import com.synsenetwork.sunflower.client.scene.LightGridBuilder;
import com.synsenetwork.sunflower.client.scene.Wind;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;

/**
 * Per-frame uniform buffers mirrored by {@code Frame} in {@code frame.slang}, and the previous frame's view.
 * {@code DynamicScene} remembers the previous camera position too; both take it from the same render state once per
 * traced frame, so {@link #resetHistory} and {@code DynamicScene.clear} must go together.
 */
final class FrameUniforms implements AutoCloseable {
    private static final int OFFSET_WORLD_TO_CLIP = 0;
    private static final int OFFSET_CLIP_TO_WORLD = 64;
    private static final int OFFSET_PREV_WORLD_TO_CLIP = 128;
    private static final int OFFSET_CAMERA_DELTA = 192;
    private static final int OFFSET_EYE = 208;
    private static final int OFFSET_FORWARD = 224;
    private static final int OFFSET_PREV_EYE = 240;
    private static final int OFFSET_PREV_FORWARD = 256;
    private static final int OFFSET_ATMOSPHERE = 272;
    private static final int OFFSET_LIGHTING = 336;
    private static final int OFFSET_SIZE = 352;
    private static final int OFFSET_LIGHT_GRID = 368;
    private static final int OFFSET_FEATURES = 384;
    private static final int OFFSET_HELD_LIGHT = 400;
    private static final int OFFSET_HELD_RADIANCE = 416;
    private static final int OFFSET_FOG = 432;
    private static final int OFFSET_VOLUMETRICS = 564;
    private static final int OFFSET_CLOUDS = 584; // Milestone #6 (24 bytes: 584..607)
    private static final int OFFSET_NIGHT_SKY = 608; // Milestone #8 (20 bytes: 608..627)
    private static final int OFFSET_MATERIALS = 628; // Milestone #4 (4 bytes: 628..631)
    private static final int OFFSET_WATER_GLASS = 632; // Milestone #3 (16 bytes: 632..647, 8B pad to 656)
    // --- Milestone #7 ---
    private static final int OFFSET_PREV_WIND = 656; // 16-byte aligned (32 bytes: 656..687)
    private static final int OFFSET_FOLIAGE = OFFSET_PREV_WIND + Wind.SIZE_BYTES; // 688..691
    // --- Milestone #7 end ---
    private static final int SIZE_BYTES = 704;

    // --- Milestone #4 ---
    // Frame.materials, mirrored in frame.slang.
    private static final int MATERIALS_INTEGRATED_PBR = 1;
    private static final int MATERIALS_GLOWING_ORES = 2;
    private static final int MATERIALS_PUDDLES = 4;
    private static final int MATERIALS_RELIEF = 8;
    // ---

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
     * @param imagesAreNew whether {@code targets} holds no previous frame. Motion vectors don't depend on the size of
     *                     the images, so they stay valid even then.
     */
    FrameView write(int frame, Matrix4fc projection, LevelRenderState state, FrameTargets targets,
                    boolean imagesAreNew) {
        ByteBuffer out = this.buffers[frame].mapped();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        var camera = state.cameraRenderState;

        CameraView view = CameraView.of(projection, camera);
        CameraView previous = this.previousView != null ? this.previousView : view;
        boolean hasHistory = this.previousView != null && !imagesAreNew;
        this.previousView = view;
        this.frameIndex++;

        view.worldToClip().get(OFFSET_WORLD_TO_CLIP, out);
        view.clipToWorld().get(OFFSET_CLIP_TO_WORLD, out);
        previous.worldToClip().get(OFFSET_PREV_WORLD_TO_CLIP, out);
        camera.pos.subtract(previous.camera()).toVector3f().get(OFFSET_CAMERA_DELTA, out);
        // Width of one pixel at distance 1.
        out.putFloat(OFFSET_CAMERA_DELTA + 12, 2 / (projection.m11() * targets.height()));

        view.eye().get(OFFSET_EYE, out);
        out.putInt(OFFSET_EYE + 12, hasHistory ? 1 : 0);
        view.forward().get(OFFSET_FORWARD, out);
        out.putInt(OFFSET_FORWARD + 12, this.frameIndex);
        previous.eye().get(OFFSET_PREV_EYE, out);
        out.putInt(OFFSET_PREV_EYE + 12, config.sunShadows ? 1 : 0);
        previous.forward().get(OFFSET_PREV_FORWARD, out);
        DebugView debugView = config.debugView != null ? config.debugView : DebugView.NONE;
        out.putInt(OFFSET_PREV_FORWARD + 12, debugView.ordinal());

        this.atmosphere.write(out, OFFSET_ATMOSPHERE, OFFSET_FOG, OFFSET_NIGHT_SKY, state, view);

        out.putFloat(OFFSET_LIGHTING, config.sunIntensity)
                .putFloat(OFFSET_LIGHTING + 4, config.ambientIntensity)
                .putFloat(OFFSET_LIGHTING + 8, config.blockLightIntensity)
                .putFloat(OFFSET_LIGHTING + 12, config.exposure);

        // --- Milestone #4 ---
        int materials = (config.integratedPbr ? MATERIALS_INTEGRATED_PBR : 0)
                | (config.glowingOres ? MATERIALS_GLOWING_ORES : 0)
                | (config.rainPuddles ? MATERIALS_PUDDLES : 0)
                | (config.textureRelief ? MATERIALS_RELIEF : 0);
        // ---
        out.putInt(OFFSET_SIZE, targets.width())
                .putInt(OFFSET_SIZE + 4, targets.height())
                // Milestone #10: only an edited file can be outside of this range.
                .putInt(OFFSET_SIZE + 8, Math.clamp(config.anisotropicFilter, 1, SunflowerConfig.MAX_ANISOTROPY))
                // Milestone #5
                .putInt(OFFSET_SIZE + 12, config.distantLightBokeh ? 1 : 0);
        // Milestone #4
        out.putInt(OFFSET_MATERIALS, materials);

        // Vanilla's block light has to do until the grid of a new world is ready.
        BlockPos gridOrigin = this.lights.origin();
        boolean emissiveLights = config.emissiveLights && gridOrigin != null;
        if (emissiveLights) {
            Vec3.atLowerCornerOf(gridOrigin).subtract(camera.pos).toVector3f().get(OFFSET_LIGHT_GRID, out);
            out.putInt(OFFSET_LIGHT_GRID + 12, LightGridBuilder.blockKey(gridOrigin));
        }

        out.putInt(OFFSET_FEATURES, emissiveLights ? 1 : 0)
                .putInt(OFFSET_FEATURES + 4, config.diffuseGi ? 1 : 0)
                .putInt(OFFSET_FEATURES + 8, config.specularReflections ? 1 : 0)
                .putFloat(OFFSET_FEATURES + 12, config.defaultRoughness);
        this.writeHeldLight(out, emissiveLights ? this.lights.heldLight() : null, camera.pos);
        out.putInt(OFFSET_HELD_RADIANCE + 12, hasHistory && emissiveLights && this.hadEmissiveLights ? 1 : 0);
        this.hadEmissiveLights = emissiveLights;

        boolean volumetricLight = config.volumetricLight && config.volumetricIntensity > 0;
        boolean coloredLightFog = config.coloredLightFog && config.volumetricIntensity > 0 && emissiveLights;
        out.putFloat(OFFSET_VOLUMETRICS, config.volumetricIntensity)
                .putInt(OFFSET_VOLUMETRICS + 4, config.fog ? 1 : 0)
                .putInt(OFFSET_VOLUMETRICS + 8, volumetricLight ? 1 : 0)
                .putInt(OFFSET_VOLUMETRICS + 12, config.lightshaftSmoke ? 1 : 0)
                .putInt(OFFSET_VOLUMETRICS + 16, coloredLightFog ? 1 : 0);

        // --- Milestone #6 ---
        boolean clouds = config.clouds && state.skyRenderState.skybox == Skybox.OVERWORLD;
        out.putInt(OFFSET_CLOUDS, clouds ? 1 : 0)
                .putFloat(OFFSET_CLOUDS + 4, config.cloudAltitude)
                .putInt(OFFSET_CLOUDS + 8, clouds && config.cloudShadows ? 1 : 0);
        this.atmosphere.writeCloudDrift(out, OFFSET_CLOUDS + 12, camera.pos);
        // --- End of milestone #6 ---

        // --- Milestone #8 ---
        out.putInt(OFFSET_NIGHT_SKY + 8, config.stars ? 1 : 0)
                .putInt(OFFSET_NIGHT_SKY + 12, config.nightNebulae ? 1 : 0)
                .putInt(OFFSET_NIGHT_SKY + 16, config.aurora ? 1 : 0);
        // --- End of milestone #8 ---

        // --- Milestone #3 ---
        out.putInt(OFFSET_WATER_GLASS, config.waterWaves ? 1 : 0)
                .putInt(OFFSET_WATER_GLASS + 4, config.waterCaustics ? 1 : 0)
                .putInt(OFFSET_WATER_GLASS + 8, config.waterFoam ? 1 : 0)
                .putInt(OFFSET_WATER_GLASS + 12, config.fancyGlass ? 1 : 0);
        // --- End of milestone #3 ---

        // --- Milestone #7 ---
        Wind wind = this.atmosphere.wind(state, config);
        (this.previousWind != null ? this.previousWind : wind).write(out, OFFSET_PREV_WIND);
        this.previousWind = wind;
        out.putInt(OFFSET_FOLIAGE, config.foliageSubsurface ? 1 : 0);
        // --- Milestone #7 end ---

        boolean traceIndirect = emissiveLights || config.diffuseGi || config.specularReflections;
        return new FrameView(emissiveLights, traceIndirect, volumetricLight || coloredLightFog, wind);
    }

    /** A range of 0 stands for no light. */
    private void writeHeldLight(ByteBuffer out, LightGrid.@Nullable HeldLight light, Vec3 camera) {
        if (light == null) {
            out.putFloat(OFFSET_HELD_LIGHT + 12, 0);
            return;
        }

        light.position().subtract(camera).toVector3f().get(OFFSET_HELD_LIGHT, out);
        out.putFloat(OFFSET_HELD_LIGHT + 12, light.range());
        light.radiance().get(OFFSET_HELD_RADIANCE, out);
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
