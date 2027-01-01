package com.synsenetwork.sunflower.client.render.upscale;

import com.synsenetwork.sunflower.client.config.UpscalingMode;
import com.synsenetwork.sunflower.client.dlss.DlssLibrary;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import org.joml.Vector2fc;
import org.jspecify.annotations.Nullable;

/**
 * One vendor's way of making the picture from a frame that was traced smaller. They all know from the frames before
 * what lies between the traced pixels, as each frame's camera rays go through other points of them, and they all take
 * the same images. {@link Upscaler} picks one and owns what they share.
 */
public interface Upscaling {
    /** Runtime effect version if the vendor reports one. */
    default String version() {
        return "";
    }

    /**
     * How large to trace for a picture. AMD's sizes unless the vendor has its own.
     *
     * @throws IllegalStateException if it can't make such a picture in this mode
     */
    default Size tracedSize(UpscalingMode mode, int pictureWidth, int pictureHeight) {
        return new Size(Math.max((int) (pictureWidth / mode.ratio), 1),
                Math.max((int) (pictureHeight / mode.ratio), 1));
    }

    /**
     * Whether it smooths the light too. It then gets {@link Frame#color} as the rays have found it, and
     * {@link Frame#guides} to tell noise from detail.
     */
    default boolean denoises() {
        return false;
    }

    /**
     * What it keeps from frame to frame for one pair of sizes.
     *
     * @param mode   for vendors that tune themselves by it
     * @param traced from {@link #tracedSize} for the same mode and picture
     * @throws IllegalStateException if the device can't run it, or was created without what it needs
     */
    Context createContext(UpscalingMode mode, Size traced, int pictureWidth, int pictureHeight);

    /** In pixels. */
    record Size(int width, int height) {
    }

    /** Render thread only. */
    interface Context {
        /**
         * Records the upscaling of one frame. It orders itself after everything recorded before and leaves the images
         * in {@code VK_IMAGE_LAYOUT_GENERAL}, but may bind pipelines and descriptor sets of its own.
         *
         * @throws IllegalStateException if the vendor's library fails
         */
        void record(GpuCommands commands, Frame frame);

        /** Doesn't wait for the GPU, so everything recorded with the context has to be finished. */
        void destroy();
    }

    /**
     * @param color        {@code R16G16B16A16_SFLOAT}: linear light, as traced
     * @param depth        {@code R32_SFLOAT}: reverse-Z, of the same size
     * @param motion       {@code R16G16B16A16_SFLOAT}: where each pixel was in the last frame minus where it is, in UV
     *                     and without the jitter
     * @param guides       {@code null} unless it {@link #denoises}
     * @param picture      {@code R16G16B16A16_SFLOAT}: where the result goes
     * @param view         where the frame was traced from
     * @param jitter       how far off the middle of their pixels the frame's camera rays went, in traced pixels
     * @param frameMs      milliseconds since the frame before
     * @param resets       whether the frames before show something else
     */
    record Frame(SunflowerImage color, SunflowerImage depth, SunflowerImage motion,
                 DlssLibrary.@Nullable Guides guides, SunflowerImage picture, CameraView view, Vector2fc jitter,
                 float frameMs, boolean resets) {
    }
}
