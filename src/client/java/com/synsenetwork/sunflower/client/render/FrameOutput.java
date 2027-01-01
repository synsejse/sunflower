package com.synsenetwork.sunflower.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.DebugView;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets;
import com.synsenetwork.sunflower.client.render.frame.FrameTargets.Target;
import com.synsenetwork.sunflower.client.render.frame.FrameView;
import com.synsenetwork.sunflower.client.render.framegen.FrameGenerator;
import com.synsenetwork.sunflower.client.render.framegen.FramePresenter;
import com.synsenetwork.sunflower.client.render.framegen.GenerationInputsPass;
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
 * the mouse points by then, lays the hands over it, encodes it for HDR and has more pictures generated in between.
 * Render thread only, except for {@link FramePresenter#exclusively}.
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

    /**
     * A picture as the next one has to know it.
     *
     * @param hasMargin whether all around it was traced too, which only then can fill what a turn exposes at the edges
     * @param shown     what the display got to see of it
     */
    private record PastPicture(TracedPicture traced, boolean hasMargin, CameraView shown) {
    }

    public final HdrOutput hdr;
    public final FrameWarp frameWarp;
    public final FrameGenerator frameGenerator;
    public final FramePresenter framePresenter;
    final HandLayerPass hands;
    private final Gpu gpu;
    private final FrameTargets targets;
    private final PicturePasses pictures;
    private final FrameWarpPass warp;
    private final GenerationInputsPass generationInputs;
    /** {@code null} if there is none that the next one could be compared to. */
    private @Nullable PastPicture previous;
    /** Whether a generated picture is shown before this frame. */
    private boolean generates;

    /** @param pictures give their exposure and an image to borrow */
    FrameOutput(Gpu gpu, Ngx ngx, SceneBindings bindings, FrameTargets targets, PicturePasses pictures) {
        this.gpu = gpu;
        this.targets = targets;
        this.pictures = pictures;
        this.hdr = new HdrOutput(gpu);
        this.frameWarp = new FrameWarp(gpu);
        this.frameGenerator = new FrameGenerator(gpu, ngx, this.hdr);
        this.framePresenter = new FramePresenter(gpu, this.frameGenerator, this.hdr);
        this.hands = new HandLayerPass(gpu, bindings);
        this.warp = new FrameWarpPass(gpu, bindings);
        this.generationInputs = new GenerationInputsPass(gpu, bindings);
    }

    /** @param isPhotoModeOpen generated frames would delay it, and most of its frames show the same */
    void beginFrame(RenderTarget target, DebugView debugView, boolean isPhotoModeOpen) {
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.frameGenerator.request(
                config.generatedFrames > 0 ? config.frameGenerator : null, target.width, target.height);
        // The view of the display's brightness shows the finished picture, and only does without generated frames.
        this.generates = debugView == DebugView.NONE && !isPhotoModeOpen && this.framePresenter.isActive();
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
        CameraView shown;
        if (this.frameWarp.isActive()) {
            this.gpu.record(trace);
            shown = this.frameWarp.latch(picture.shown(), camera);
            this.beginGeneratedFrame(target, shown, picture.view().frameMs());
            this.gpu.record(commands -> {
                // The GPU has nothing to do in between, unlike with a queue of frames.
                commands.mark(Section.GAPS, "idle for late latch");
                this.record(commands, target, picture, shown);
            });
            this.frameWarp.submitPicture();
        } else {
            shown = picture.shown();
            this.beginGeneratedFrame(target, shown, picture.view().frameMs());
            this.gpu.record(commands -> {
                trace.accept(commands);
                this.record(commands, target, picture, shown);
            });
        }

        boolean isComparable = picture.view().picture().isFinished() && picture.view().pictureScale() == 1;
        this.previous = isComparable ? new PastPicture(picture.traced(), this.frameWarp.isActive(), shown) : null;
    }

    /**
     * Tells the frame generator what this frame shows, or frees what it holds. Outside of the frame's command buffers,
     * as new images need commands of their own.
     */
    private void beginGeneratedFrame(RenderTarget target, CameraView shown, float frameMs) {
        if (!this.generates) {
            this.frameGenerator.release();
            this.generationInputs.release();
            return;
        }

        // Its motion vectors lead nowhere without the views of the frame before.
        if (this.previous == null) {
            this.frameGenerator.resetHistory();
        }
        boolean warps = SunflowerConfig.HANDLER.instance().frameWarp;
        if (warps || this.targets.width() != target.width || this.targets.height() != target.height) {
            this.generationInputs.resize(target.width, target.height);
            this.frameGenerator.beginFrame(
                    this.generationInputs.depth(), this.generationInputs.motion(), shown, frameMs);
        } else {
            this.generationInputs.release();
            this.frameGenerator.beginFrame(this.targets.image(Target.DEPTH),
                    this.targets.image(Target.PICTURE_MOTION), shown, frameMs);
        }
    }

    /**
     * Draws the finished picture into vanilla's main target. With no lead or late turn, it only has a margin more than
     * the display shows, which display mapping crops. The next turn and frame generation get all of it.
     */
    private void record(GpuCommands commands, RenderTarget target, Picture picture, CameraView shown) {
        // The hands reuse post-processing scratch and exposure, and the warp and generation read the picture.
        commands.barriers.computeToCompute();
        if (this.hands.hasHands()) {
            this.hands.record(commands, this.pictures.exposure(), this.pictures.scratch());
        }

        PastPicture previous = this.previous;
        TracedPicture turned = picture.traced();
        if (shown != picture.ahead()) {
            TracedPicture edges = previous != null && previous.hasMargin() ? previous.traced() : null;
            turned = this.warp.record(commands, picture.traced(), edges, shown);
        }
        if (this.generationInputs.isNeeded()) {
            this.generationInputs.record(
                    commands, picture.traced(), this.targets.image(Target.PICTURE_MOTION), shown,
                    previous != null ? previous.traced().view() : null, previous != null ? previous.shown() : null);
        }

        ImageView targetColor = ImageView.colorOf(target);
        SunflowerImage backdrop = this.hdr.backdrop(commands, turned.color(), picture.look(),
                picture.view().pictureScale(), this.pictures.scratch(), targetColor);
        commands.barriers.computeToOutput();
        this.hdr.show(commands, turned, backdrop, targetColor, ImageView.depthOf(target));
    }

    /**
     * Once vanilla's main target shows all of the world and none of what stays in place on screen: hands, effects
     * like fire before the eyes, the crosshair of F3, and the HUD. Generated frames only move what is there now, and
     * the hands go on top of it.
     */
    public void endWorld(RenderTarget target) {
        boolean isGenerating = this.frameGenerator.isGenerating();
        if (!isGenerating && !this.hands.hasHands()) {
            return;
        }

        // The generator's picture of the world is encoded for the display with HDR, and no backdrop for the hands.
        this.hands.prepareBackdrop(isGenerating && !this.hdr.display.isHdr());
        this.gpu.record(commands -> {
            // Vanilla has just drawn its overlays there.
            commands.barriers.full();
            commands.mark(Section.GAPS, "world overlays");
            ImageView color = ImageView.colorOf(target);
            ImageView backdrop = null;
            if (isGenerating) {
                backdrop = this.frameGenerator.keepWorldPicture(commands, color);
                this.gpu.profiler.count("generation snapshot pixels", (long) target.width * target.height);
                commands.mark(Section.GENERATION, "generation snapshot");
            }
            this.hands.draw(commands, backdrop, color);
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
        this.frameGenerator.resetHistory();
        this.previous = null;
    }

    long imageBytes() {
        return this.hdr.imageBytes() + this.frameGenerator.imageBytes() + this.hands.imageBytes()
                + this.warp.imageBytes() + this.generationInputs.imageBytes();
    }

    /** Frees everything that is as large as the screen. The pipelines stay. */
    void release() {
        this.frameGenerator.release();
        this.hdr.release();
        this.hands.release();
        this.warp.release();
        this.generationInputs.release();
    }

    @Override
    public void close() {
        this.framePresenter.close();
        this.frameGenerator.close();
        this.hdr.close();
        this.frameWarp.close();
        this.hands.close();
        this.warp.close();
        this.generationInputs.close();
    }
}
