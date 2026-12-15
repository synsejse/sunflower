package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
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
    private static final int SIZE_BYTES = 336;

    /**
     * Where a frame was seen from. The matrix, eye and forward axis are relative to {@code camera}.
     *
     * @param eye     where camera rays start, which view bobbing moves off the camera position
     * @param forward the axis that depth is linear along
     */
    private record View(Vec3 camera, Matrix4f worldToClip, Vector3f eye, Vector3f forward) {
    }

    private final VkBufferAlloc[] buffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
    /** {@code null} until a frame has been written since the last reset. */
    private View previousView;
    private int frameIndex;
    private boolean closed;

    FrameUniforms(VkContext ctx) {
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
    void write(int frame, Matrix4fc projection, LevelRenderState state, FrameTargets targets, boolean imagesAreNew) {
        ByteBuffer out = this.buffers[frame].mapped();
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        var camera = state.cameraRenderState;

        Matrix4f worldToClip = projection.mul(camera.viewRotationMatrix, new Matrix4f());
        Matrix4f clipToWorld = worldToClip.invert(new Matrix4f());
        // All rays meet in one point, and w grows along the view axis, whatever effects the projection contains.
        Vector3f eye = new Vector3f(clipToWorld.m20(), clipToWorld.m21(), clipToWorld.m22()).div(clipToWorld.m23());
        Vector3f forward = new Vector3f(worldToClip.m03(), worldToClip.m13(), worldToClip.m23()).normalize();

        View view = new View(camera.pos, worldToClip, eye, forward);
        View previous = this.previousView != null ? this.previousView : view;
        boolean hasHistory = this.previousView != null && !imagesAreNew;
        this.previousView = view;

        worldToClip.get(OFFSET_WORLD_TO_CLIP, out);
        clipToWorld.get(OFFSET_CLIP_TO_WORLD, out);
        previous.worldToClip.get(OFFSET_PREV_WORLD_TO_CLIP, out);
        camera.pos.subtract(previous.camera).toVector3f().get(OFFSET_CAMERA_DELTA, out);
        // Width of one pixel at distance 1.
        out.putFloat(OFFSET_CAMERA_DELTA + 12, 2 / (projection.m11() * targets.height()));

        eye.get(OFFSET_EYE, out);
        out.putInt(OFFSET_EYE + 12, hasHistory ? 1 : 0);
        forward.get(OFFSET_FORWARD, out);
        out.putInt(OFFSET_FORWARD + 12, this.frameIndex++);
        previous.eye.get(OFFSET_PREV_EYE, out);
        out.putInt(OFFSET_PREV_EYE + 12, config.sunShadows ? 1 : 0);
        previous.forward.get(OFFSET_PREV_FORWARD, out);
        DebugView debugView = config.debugView != null ? config.debugView : DebugView.NONE;
        out.putInt(OFFSET_PREV_FORWARD + 12, debugView.ordinal());

        var sky = state.skyRenderState;
        boolean hasSun = sky.skybox == Skybox.OVERWORLD;
        Vector3f sun = new Vector3f(-Mth.sin(sky.sunAngle), Mth.cos(sky.sunAngle), 0);
        sun.get(OFFSET_SUN, out);
        out.putFloat(OFFSET_SUN + 12, hasSun ? sky.rainBrightness : 0);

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
                .putInt(OFFSET_SIZE + 4, targets.height());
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
