package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.LightGrid;
import com.synsenetwork.sunflower.client.scene.LightGridBuilder;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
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
    private static final int OFFSET_SUN = 272;
    private static final int OFFSET_FOG = 288;
    private static final int OFFSET_LIGHTING = 304;
    private static final int OFFSET_SIZE = 320;
    private static final int OFFSET_LIGHT_GRID = 336;
    private static final int OFFSET_FEATURES = 352;
    private static final int OFFSET_HELD_LIGHT = 368;
    private static final int OFFSET_HELD_RADIANCE = 384;
    private static final int SIZE_BYTES = 400;

    private final LightGrid lights;
    private final VkBufferAlloc[] buffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    /** {@code null} until a frame has been written since the last reset. */
    private CameraView previousView;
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

        var sky = state.skyRenderState;
        boolean hasSun = sky.skybox == Skybox.OVERWORLD;
        Vector3f sun = new Vector3f(-Mth.sin(sky.sunAngle), Mth.cos(sky.sunAngle), 0);
        sun.get(OFFSET_SUN, out);
        float sunStrength = hasSun ? sky.rainBrightness : 0;
        out.putFloat(OFFSET_SUN + 12, sunStrength);

        var fog = camera.fogData.color;
        out.putFloat(OFFSET_FOG, fog.x)
                .putFloat(OFFSET_FOG + 4, fog.y)
                .putFloat(OFFSET_FOG + 8, fog.z)
                .putInt(OFFSET_FOG + 12, hasSun ? 1 : 0);

        out.putFloat(OFFSET_LIGHTING, config.sunIntensity)
                .putFloat(OFFSET_LIGHTING + 4, config.ambientIntensity)
                .putFloat(OFFSET_LIGHTING + 8, config.blockLightIntensity)
                .putFloat(OFFSET_LIGHTING + 12, config.exposure);

        out.putInt(OFFSET_SIZE, targets.width())
                .putInt(OFFSET_SIZE + 4, targets.height())
                .putInt(OFFSET_SIZE + 8, 0)
                .putInt(OFFSET_SIZE + 12, 0);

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

        boolean traceIndirect = emissiveLights || config.diffuseGi || config.specularReflections;
        return new FrameView(emissiveLights, traceIndirect);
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
