package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.client.gpu.ColorSpace;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import net.minecraft.world.phys.Vec3;

/**
 * One vendor's way of making the pictures between the last frame and this one, from the two finished pictures and from
 * where the surfaces moved. It only makes the pictures: {@link FrameGenerator} picks one and owns what they share, and
 * {@link FramePresenter} shows the result.
 */
public interface FrameGeneration {
    /** Runtime effect version if the vendor reports one. */
    default String version() {
        return "";
    }

    /** How many pictures it can make between two frames. */
    default int maxPictures() {
        return 1;
    }

    /**
     * What it keeps from frame to frame for pictures of one size and format: {@code R8G8B8A8_UNORM} with sRGB values
     * like vanilla's main target, or {@code R16G16B16A16_SFLOAT} as an HDR display takes them (see {@code HdrOutput}).
     *
     * @param worldPicture the image that holds each frame's world, without what stays in place on screen, by the time
     *                     of {@link Context#record}
     * @throws IllegalStateException if the device can't run it, or was created without what it needs
     */
    Context createContext(int pictureWidth, int pictureHeight, SunflowerImage worldPicture);

    /** Render thread only. */
    interface Context {
        /**
         * Records the making of one picture, in turn for all that lie between two frames. It orders itself after
         * dispatches and transfers recorded before and leaves the images in {@code VK_IMAGE_LAYOUT_GENERAL}, but may
         * bind pipelines and descriptor sets of its own.
         *
         * @throws IllegalStateException if the vendor's library fails
         */
        void record(GpuCommands commands, Frame frame);

        /** Doesn't wait for the GPU, so everything recorded with the context has to be finished. */
        void destroy();
    }

    /**
     * @param number          grows by one per frame
     * @param index           which of the pictures between the last frame and this one to make, from 1 for the earliest
     * @param count           how many there are, evenly spaced
     * @param depth           {@code R32_SFLOAT}, as large as the picture: reverse-Z
     * @param motion          Two or four FP16 channels of the same size, where each pixel was in the last frame
     *                        minus where it is, in UV and without the jitter
     * @param view            where the frame is seen from
     * @param anchor          the place in the world that camera positions are to be counted from, as floats get too
     *                        coarse far from the origin. It only changes with {@code resets}.
     * @param frameMs         milliseconds since the frame before
     * @param finishedPicture the frame as the display gets it, with everything on it
     * @param between         where the result goes
     * @param colorSpace      how all three pictures are encoded
     * @param peakNits        the brightest that an HDR display can show
     * @param resets          whether the frames before show something else, so that there is nothing in between
     */
    record Frame(long number, int index, int count, SunflowerImage depth, SunflowerImage motion, CameraView view,
                 Vec3 anchor, float frameMs, ImageView finishedPicture, SunflowerImage between,
                 ColorSpace colorSpace, int peakNits, boolean resets) {
    }
}
