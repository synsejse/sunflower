package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.scene.SectionBlasManager;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Owns the scene and decides whether vanilla still draws the world. Nothing traces the scene yet, so it stays
 * disabled. Render thread only, except for {@link #isEnabled} and the queue of {@link #sections}.
 */
public final class SunflowerRenderer implements AutoCloseable {
    private static SunflowerRenderer instance;
    private static volatile boolean enabled;

    private final VkContext ctx = new VkContext();
    private final SectionBlasManager sections = new SectionBlasManager(this.ctx);
    private final Matrix4f projection = new Matrix4f();

    private SunflowerRenderer() {
    }

    public static void start() {
        instance = new SunflowerRenderer();
    }

    /** Keeps the instance, because mesh workers may still be about to add to its queue. */
    public static void stop() {
        enabled = false;
        if (instance != null) {
            instance.close();
        }
    }

    /** Whether sections are meshed for ray tracing. Any thread. */
    public static boolean isEnabled() {
        return enabled;
    }

    /** Whether this frame is traced. Not for panoramas: six views in one submission would share a frame's buffers. */
    public static boolean isActive() {
        return enabled && !Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState
                .cameraRenderState.isPanoramicMode;
    }

    /** Only while {@link #isEnabled}. */
    public static SectionBlasManager sections() {
        return instance.sections;
    }

    public static void releaseScene() {
        if (instance != null) {
            instance.sections.clear();
        }
    }

    public static void setProjection(Matrix4fc projection) {
        if (instance != null) {
            instance.projection.set(projection);
        }
    }

    @Override
    public void close() {
        this.sections.close();
    }
}
