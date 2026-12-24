package com.synsenetwork.sunflower.client.render.environment;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * The End's sky as mods like BetterEnd draw it, which {@code composite_pass.slang} shows in place of Sunflower's own.
 * They hook into the start of vanilla's main pass, when the traced picture is there already. So what they draw then
 * stays hidden, and only tells that the next frame should let them draw into an image of its own before.
 */
public final class ModSky implements AutoCloseable {
    /** Vanilla's {@code LevelRenderer}, whose method for the main pass mods hook into. */
    public interface Source {
        /** Draws vanilla's End sky and what mods draw between it and the terrain. */
        void sunflower$drawSky(RenderPass renderPass);
    }

    private final ProjectionMatrixBuffer projection = new ProjectionMatrixBuffer("sunflower mod sky");
    private @Nullable TextureTarget target;
    private boolean exists;
    private boolean isDrawing;
    private boolean isShown;

    /** @param hasDrawn whether mods have drawn anything before the terrain in vanilla's main pass */
    public void endHidden(boolean hasDrawn) {
        this.exists = hasDrawn;
    }

    /** Draws it as the camera rays of a frame see it. Outside of any render pass. */
    public void draw(Source source, LevelRenderState state, FrameView view) {
        this.isShown = this.exists && SunflowerConfig.HANDLER.instance().modSkies
                && state.skyRenderState.skybox == Skybox.END;
        if (!this.isShown) {
            this.release();
            return;
        }

        int width = view.picture().tracedWidth();
        int height = view.picture().tracedHeight();
        if (this.target == null) {
            this.target = new TextureTarget(
                    "Sunflower mod sky", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        } else if (this.target.width != width || this.target.height != height) {
            this.target.resize(width, height);
        }

        // Mods turn the sky by vanilla's view themselves, which the traced one differs from with frame warp.
        Matrix4f viewToClip = new Matrix4f()
                .translation(-2 * view.jitter().x() / width, -2 * view.jitter().y() / height, 0)
                .mul(view.camera().worldToClip())
                .mul(state.cameraRenderState.viewRotationMatrix.invert(new Matrix4f()));
        GpuBufferSlice vanillaProjection = RenderSystem.getProjectionMatrixBuffer();
        ProjectionType vanillaType = RenderSystem.getProjectionType();
        RenderSystem.setProjectionMatrix(this.projection.getBuffer(viewToClip), vanillaType);
        this.isDrawing = true;
        try (RenderPass renderPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Sunflower mod sky", this.target.getColorTextureView(), Optional.of(new Vector4f()),
                this.target.getDepthTextureView(), OptionalDouble.of(0))) {
            RenderSystem.bindDefaultUniforms(renderPass);
            source.sunflower$drawSky(renderPass);
        } finally {
            this.isDrawing = false;
            RenderSystem.setProjectionMatrix(vanillaProjection, vanillaType);
        }
    }

    /** Whether what mods draw right now goes into the image, and not into vanilla's main target. */
    public boolean isDrawing() {
        return this.isDrawing;
    }

    /** The image of this frame, as large as the traced picture, or 0 if Sunflower's own sky shows. */
    public long view() {
        return this.isShown ? ((VulkanGpuTextureView) this.target.getColorTextureView()).vkImageView() : 0;
    }

    private void release() {
        if (this.target != null) {
            this.target.destroyBuffers();
            this.target = null;
        }
    }

    @Override
    public void close() {
        this.release();
        this.projection.close();
    }
}
