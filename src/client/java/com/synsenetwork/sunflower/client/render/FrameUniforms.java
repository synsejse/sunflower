package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

import java.nio.ByteBuffer;

/** What primary_sun.slang knows about the frame; its {@code Frame} struct has the same order. */
final class FrameUniforms {
    static final int SIZE = 2 * 64 + 4 * 16;

    private FrameUniforms() {
    }

    static void write(ByteBuffer out, Matrix4fc projection, LevelRenderState state, int width, int height) {
        var camera = state.cameraRenderState;
        // Both are relative to the camera position, like the TLAS.
        Matrix4f worldToClip = projection.mul(camera.viewRotationMatrix, new Matrix4f());
        worldToClip.get(0, out);
        worldToClip.invert(new Matrix4f()).get(64, out);

        var sky = state.skyRenderState;
        boolean hasSun = sky.skybox == Skybox.OVERWORLD;
        Vector3f sun = new Vector3f(-Mth.sin(sky.sunAngle), Mth.cos(sky.sunAngle), 0);
        sun.get(128, out);
        out.putFloat(140, hasSun ? sky.rainBrightness : 0);

        var fog = camera.fogData.color;
        out.putFloat(144, fog.x).putFloat(148, fog.y).putFloat(152, fog.z);
        out.putInt(156, hasSun ? 1 : 0);

        SunflowerConfig config = SunflowerConfig.get();
        out.putInt(160, width).putInt(164, height);
        // Width of a pixel at distance 1.
        out.putFloat(168, 2 / (projection.m11() * height));
        out.putInt(172, config.sunShadows ? 1 : 0);

        out.putFloat(176, config.sunIntensity)
                .putFloat(180, config.ambientIntensity)
                .putFloat(184, config.blockLightIntensity)
                .putFloat(188, config.exposure);
    }
}
