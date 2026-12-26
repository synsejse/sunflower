package com.synsenetwork.sunflower.client.render.environment;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPass.RenderArea;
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
 *
 * <p>Mirrors show other parts of it than the camera sees. For them, {@code end_mirrors.slang} has it all around the
 * camera.
 */
public final class ModSky implements AutoCloseable {
    /** Vanilla's {@code LevelRenderer}, whose method for the main pass mods hook into. */
    public interface Source {
        /** Draws vanilla's End sky and what mods draw between it and the terrain. */
        void sunflower$drawSky(RenderPass renderPass);
    }

    /** The sides of a cube around the camera: those along x, y and z in one row, the opposite ones in the other. */
    private static final int CUBE_SIDES = 6;
    private static final int CUBE_COLUMNS = 3;
    private static final int CUBE_ROWS = 2;
    private static final int CUBE_SIDE_PIXELS = 256;
    private static final float NEAR_PLANE = 0.05F;

    private final ProjectionMatrixBuffer projection = new ProjectionMatrixBuffer("sunflower mod sky");
    private @Nullable TextureTarget target;
    private @Nullable TextureTarget cube;
    private int nextSide;
    private boolean exists;
    private boolean isDrawing;
    private boolean isShown;

    /** @param hasDrawn whether mods have drawn anything before the terrain in vanilla's main pass */
    public void endHidden(boolean hasDrawn) {
        this.exists = hasDrawn;
    }

    /** Settles whether this frame shows it. Before the frame's uniforms are written, which tell shaders. */
    public void beginFrame(LevelRenderState state) {
        this.isShown = this.exists && SunflowerConfig.HANDLER.instance().modSkies
                && state.skyRenderState.skybox == Skybox.END;
        if (!this.isShown) {
            this.release();
        }
    }

    /** Draws it as the camera rays of a frame see it, if the frame shows it. Outside of any render pass. */
    public void draw(Source source, LevelRenderState state, FrameView view) {
        if (!this.isShown) {
            return;
        }

        int width = view.picture().tracedWidth();
        int height = view.picture().tracedHeight();
        if (this.target == null) {
            this.target = this.createTarget(width, height);
        } else if (this.target.width != width || this.target.height != height) {
            this.target.resize(width, height);
        }

        // Mods turn the sky by vanilla's view themselves, which the traced one differs from with frame warp.
        Matrix4f viewToWorld = state.cameraRenderState.viewRotationMatrix.invert(new Matrix4f());
        this.draw(source, this.target, new RenderArea(0, 0, width, height), new Matrix4f()
                .translation(-2 * view.jitter().x() / width, -2 * view.jitter().y() / height, 0)
                .mul(view.camera().worldToClip())
                .mul(viewToWorld));

        // These skies turn so slowly that one side of the cube per frame is enough, once it has all of them.
        int sides = 1;
        if (this.cube == null) {
            this.cube = this.createTarget(CUBE_COLUMNS * CUBE_SIDE_PIXELS, CUBE_ROWS * CUBE_SIDE_PIXELS);
            sides = CUBE_SIDES;
        }
        for (int i = 0; i < sides; i++) {
            this.nextSide = (this.nextSide + 1) % CUBE_SIDES;
            int column = this.nextSide % CUBE_COLUMNS;
            int row = this.nextSide / CUBE_COLUMNS;
            this.draw(source, this.cube, new RenderArea(
                    column * CUBE_SIDE_PIXELS, row * CUBE_SIDE_PIXELS, CUBE_SIDE_PIXELS, CUBE_SIDE_PIXELS),
                    this.worldToSide(column, row).mul(viewToWorld));
        }
    }

    private TextureTarget createTarget(int width, int height) {
        return new TextureTarget("Sunflower mod sky", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
    }

    /**
     * The projection onto one side of the cube, moved and scaled to its place in the image. {@code cubeUv} in
     * {@code end_mirrors.slang} finds the same place. Mirrored along x, y and z, which keeps the winding of triangles.
     */
    private Matrix4f worldToSide(int column, int row) {
        float towards = row == 0 ? 1 : -1;
        Matrix4f projection = new Matrix4f().zero()
                .setRowColumn(0, (column + 1) % CUBE_COLUMNS, -towards)
                .setRowColumn(1, (column + 2) % CUBE_COLUMNS, 1)
                .setRowColumn(2, 3, NEAR_PLANE)
                .setRowColumn(3, column, towards);
        return new Matrix4f()
                .translation((2F * column + 1) / CUBE_COLUMNS - 1, (2F * row + 1) / CUBE_ROWS - 1, 0)
                .scale(1F / CUBE_COLUMNS, 1F / CUBE_ROWS, 1)
                .mul(projection);
    }

    private void draw(Source source, TextureTarget target, RenderArea area, Matrix4f viewToClip) {
        GpuBufferSlice vanillaProjection = RenderSystem.getProjectionMatrixBuffer();
        ProjectionType vanillaType = RenderSystem.getProjectionType();
        RenderSystem.setProjectionMatrix(this.projection.getBuffer(viewToClip), vanillaType);
        this.isDrawing = true;
        try (RenderPass renderPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Sunflower mod sky", target.getColorTextureView(), Optional.of(new Vector4f()),
                target.getDepthTextureView(), OptionalDouble.of(0), area)) {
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

    public boolean isShown() {
        return this.isShown;
    }

    /** The image of this frame, as large as the traced picture, or 0 if Sunflower's own sky shows. */
    public long view() {
        return this.isShown ? ((VulkanGpuTextureView) this.target.getColorTextureView()).vkImageView() : 0;
    }

    /** All around the camera, or {@code null} if Sunflower's own sky shows. */
    public @Nullable VulkanGpuTextureView aroundCamera() {
        return this.cube != null ? (VulkanGpuTextureView) this.cube.getColorTextureView() : null;
    }

    public void release() {
        if (this.target != null) {
            this.target.destroyBuffers();
            this.target = null;
        }
        if (this.cube != null) {
            this.cube.destroyBuffers();
            this.cube = null;
        }
    }

    @Override
    public void close() {
        this.release();
        this.projection.close();
    }
}
