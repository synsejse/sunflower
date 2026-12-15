package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;

/** Per-frame uniform buffers mirrored by {@code Frame} in {@code primary_sun.slang}. */
final class FrameUniforms implements AutoCloseable {
    private static final int OFFSET_WORLD_TO_CLIP = 0;
    private static final int OFFSET_CLIP_TO_WORLD = 64;
    private static final int OFFSET_SUN = 128;
    private static final int OFFSET_FOG = 144;
    private static final int OFFSET_VIEWPORT = 160;
    private static final int OFFSET_LIGHTING = 176;
    private static final int SIZE_BYTES = 192;

    private final VkBufferAlloc[] buffers = new VkBufferAlloc[VkContext.FRAMES_IN_FLIGHT];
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

    void write(int frame, Matrix4fc projection, LevelRenderState state, int width, int height) {
        ByteBuffer out = this.buffers[frame].mapped();
        var camera = state.cameraRenderState;

        // Both matrices are camera-relative, matching the TLAS transforms.
        Matrix4f worldToClip = projection.mul(camera.viewRotationMatrix, new Matrix4f());
        worldToClip.get(OFFSET_WORLD_TO_CLIP, out);
        worldToClip.invert(new Matrix4f()).get(OFFSET_CLIP_TO_WORLD, out);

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

        SunflowerConfig config = SunflowerConfig.get();
        out.putInt(OFFSET_VIEWPORT, width)
                .putInt(OFFSET_VIEWPORT + 4, height)
                // Width of one pixel at distance 1.
                .putFloat(OFFSET_VIEWPORT + 8, 2 / (projection.m11() * height))
                .putInt(OFFSET_VIEWPORT + 12, config.sunShadows ? 1 : 0);

        out.putFloat(OFFSET_LIGHTING, config.sunIntensity)
                .putFloat(OFFSET_LIGHTING + 4, config.ambientIntensity)
                .putFloat(OFFSET_LIGHTING + 8, config.blockLightIntensity)
                .putFloat(OFFSET_LIGHTING + 12, config.exposure);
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
