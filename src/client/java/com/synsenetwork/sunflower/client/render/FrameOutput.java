package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.render.hand.HandLayerPass;
import com.synsenetwork.sunflower.client.render.hdr.HdrOutput;
import com.synsenetwork.sunflower.client.render.post.PictureLook;
import com.synsenetwork.sunflower.client.render.warp.FrameWarp;
import com.synsenetwork.sunflower.client.render.warp.FrameWarpPass;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.scene.dynamic.HandArea;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Brings the picture that {@link PicturePasses} have made to vanilla's main target and the display: turns it to where
 * the mouse points by then, lays the hands over it and encodes it for HDR. Render thread only.
 */
public final class FrameOutput implements AutoCloseable {
    /**
     * A picture on its way to the display.
     *
     * @param look  how it was exposed, and how to grade it
     * @param shown what vanilla's camera saw when the frame began
     * @param ahead from where it was traced instead, as the camera would have turned there by now. The traced picture
     *              has a margin around that.
     */
    record Picture(TracedPicture traced, FrameView view, PictureLook look, CameraView shown, CameraView ahead) {
    }

    public final HdrOutput hdr;
    public final FrameWarp frameWarp;
    final HandLayerPass hands;
    private final Gpu gpu;
    private final PicturePasses pictures;
    private final FrameWarpPass warp;
    /** The last traced picture with a full margin for the warp, or {@code null} without one. */
    private @Nullable TracedPicture previous;

    /** @param pictures give their exposure and an image to borrow */
    FrameOutput(Gpu gpu, SceneBindings bindings, PicturePasses pictures) {
        this.gpu = gpu;
        this.pictures = pictures;
        this.hdr = new HdrOutput(gpu);
        this.frameWarp = new FrameWarp(gpu);
        this.hands = new HandLayerPass(gpu, bindings);
        this.warp = new FrameWarpPass(gpu, bindings);
    }

    /**
     * Outside of the frame's command buffers, as new images need commands of their own.
     *
     * @param handArea where the display shows the hands, {@code null} if it doesn't
     */
    void prepareImages(RenderTarget target, FrameView view, DebugView debugView, @Nullable HandArea handArea,
                       boolean holdsLight) {
        this.hdr.beginFrame(target.width, target.height, debugView, view.picture().upscaled());
        this.hands.beginFrame(handArea, target.width, target.height, holdsLight);
        if (view.picture().warps()) {
            this.warp.resize(target.width, target.height);
        } else {
            this.warp.release();
        }
    }

    /**
     * Has the GPU trace a frame and show it in vanilla's main target. With the frame warp, the GPU is done tracing
     * before this looks at the mouse again and shows the rest.
     *
     * @param trace records everything up to the finished picture
     */
    void show(RenderTarget target, CameraRenderState camera, Picture picture, Consumer<GpuCommands> trace) {
        if (this.frameWarp.isActive()) {
            this.gpu.record(trace);
            CameraView shown = this.frameWarp.latch(picture.shown(), camera);
            this.gpu.record(commands -> {
                // The GPU has nothing to do in between, unlike with a queue of frames.
                commands.mark(Section.GAPS, "idle for late latch");
                this.record(commands, target, picture, shown);
            });
            this.frameWarp.submitPicture();
        } else {
            this.gpu.record(commands -> {
                trace.accept(commands);
                this.record(commands, target, picture, picture.shown());
            });
        }

        this.previous = this.frameWarp.isActive() && picture.view().picture().isFinished()
                && picture.view().pictureScale() == 1 ? picture.traced() : null;
    }

    /**
     * Draws the finished picture into vanilla's main target. With no lead or late turn, it only has a margin more than
     * the display shows, which display mapping crops. The next turn gets all of it.
     */
    private void record(GpuCommands commands, RenderTarget target, Picture picture, CameraView shown) {
        // The hands reuse post-processing scratch and exposure, and the warp reads the picture.
        commands.barriers.computeToCompute();
        if (this.hands.hasHands()) {
            this.hands.record(commands, this.pictures.exposure(), this.pictures.scratch());
        }

        TracedPicture turned = picture.traced();
        if (shown != picture.ahead()) {
            turned = this.warp.record(commands, picture.traced(), this.previous, shown);
        }

        ImageView targetColor = ImageView.colorOf(target);
        SunflowerImage backdrop = this.hdr.backdrop(commands, turned.color(), picture.look(),
                picture.view().pictureScale(), this.pictures.scratch(), targetColor);
        commands.barriers.computeToOutput();
        this.hdr.show(commands, turned, backdrop, targetColor, ImageView.depthOf(target));
    }

    /** Draws the hands over the world before vanilla lays the screen effects and HUD on top. */
    public void drawHands(RenderTarget target) {
        if (!this.hands.hasHands()) {
            return;
        }

        this.gpu.record(commands -> {
            commands.barriers.full();
            commands.mark(Section.GAPS, "world overlays");
            this.hands.draw(commands, ImageView.colorOf(target));
            commands.mark(Section.POST, "hand overlay");
        });
    }

    /** As after a change of world, from which on the camera turns anew too. */
    void resetHistory() {
        this.frameWarp.resetHistory();
        this.hands.resetHistory();
        this.resetPictureHistory();
    }

    /** Only the finished picture. The way that the camera turns still holds. */
    void resetPictureHistory() {
        this.previous = null;
    }

    long imageBytes() {
        return this.hdr.imageBytes() + this.hands.imageBytes() + this.warp.imageBytes();
    }

    /** Frees everything that is as large as the screen. The pipelines stay. */
    void release() {
        this.hdr.release();
        this.hands.release();
        this.warp.release();
    }

    @Override
    public void close() {
        this.hdr.close();
        this.frameWarp.close();
        this.hands.close();
        this.warp.close();
    }
}
