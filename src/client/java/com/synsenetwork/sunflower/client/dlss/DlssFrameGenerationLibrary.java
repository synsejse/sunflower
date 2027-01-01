package com.synsenetwork.sunflower.client.dlss;

import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;

/**
 * NVIDIA's DLSS Frame Generation through NGX, without Streamline: what the helpers of
 * {@code nvsdk_ngx_helpers_dlssg_vk.h} in the DLSS SDK v310.9.16 put into the parameter map, by the names of
 * {@code nvsdk_ngx_defs_dlssg.h}. It only makes the pictures between two frames: showing them is up to the caller, as
 * the DLSS-FG programming guide asks of applications that use NGX directly.
 */
public final class DlssFrameGenerationLibrary {
    /** The one GPU of the device. */
    private static final int NODE_MASK = 1;
    /** {@code NVSDK_NGX_DLSSG_Opt_Eval_Params}'s default. */
    private static final float MIN_RELATIVE_DEPTH_SEPARATION = 40;
    private static final int MATRIX_FLOATS = 16;

    /**
     * Where a frame was seen from, in any space that stays the same from frame to frame. The matrices have no jitter.
     * NGX takes them as {@code float[4][4]} rows for row vectors, which holds the same numbers in the same order as
     * JOML's columns for column vectors.
     *
     * @param up                 towards row 0 of the images
     * @param verticalAngle      of the whole picture, in radians
     * @param aspectRatio        the picture's width over its height
     * @param viewToClip         from the space around the camera whose x axis is {@code right}, y axis {@code up} and
     *                           -z axis {@code forward}
     * @param clipToPreviousClip from this frame's clip space to the last one's, for the same points of the world
     */
    public record Camera(Vector3fc position, Vector3fc up, Vector3fc right, Vector3fc forward, float nearDistance,
                         float farDistance, float verticalAngle, float aspectRatio, Matrix4fc viewToClip,
                         Matrix4fc clipToPreviousClip) {
    }

    /** What NGX keeps of one frame generator, and the map that its inputs go through. */
    public record Feature(MemorySegment handle, NgxParameters parameters) {
    }

    private final NgxLibrary library;
    private final int maxFramesBetween;

    private DlssFrameGenerationLibrary(NgxLibrary library, int maxFramesBetween) {
        this.library = library;
        this.maxFramesBetween = maxFramesBetween;
    }

    /** @throws IllegalStateException with the reason if DLSS frame generation can't run here */
    public static DlssFrameGenerationLibrary load(Ngx ngx) {
        NgxLibrary library = ngx.require(NgxFeature.FRAME_GENERATION);
        // GPUs that can only make one don't set it.
        int maxFramesBetween = ngx.capabilities().getUnsigned("DLSSG.MultiFrameCountMax").orElse(1);
        return new DlssFrameGenerationLibrary(library, Math.max(maxFramesBetween, 1));
    }

    /** How many pictures between two frames the GPU can make: more than one is Multi Frame Generation. */
    public int maxFramesBetween() {
        return this.maxFramesBetween;
    }

    /**
     * A frame generator for pictures of one size, as {@code NGX_VK_CREATE_DLSSG} makes it. The depth and motion it gets
     * are as large as the pictures.
     *
     * @param pictureFormat of the finished pictures
     * @param commands      records what it readies on the GPU, which has to run before the first {@link #evaluate}
     * @throws IllegalStateException with what NGX returned
     */
    public Feature create(VkDevice device, GpuCommands commands, int pictureWidth, int pictureHeight,
                          PixelFormat pictureFormat) {
        NgxParameters parameters = this.library.capabilityParameters();
        try {
            parameters.setUnsigned("CreationNodeMask", NODE_MASK);
            parameters.setUnsigned("VisibilityNodeMask", NODE_MASK);
            parameters.setUnsigned("Width", pictureWidth);
            parameters.setUnsigned("Height", pictureHeight);
            // Its own names, which other features don't read.
            parameters.setUnsigned("DLSSG.Width", pictureWidth);
            parameters.setUnsigned("DLSSG.Height", pictureHeight);
            parameters.setUnsigned("DLSSG.BackbufferFormat", pictureFormat.vulkan);
            MemorySegment handle = this.library.createFeature(device.address(), commands.buffer.address(),
                    NgxFeature.FRAME_GENERATION.id, parameters);
            return new Feature(handle, parameters);
        } catch (IllegalStateException e) {
            parameters.close();
            throw e;
        }
    }

    /**
     * Records one picture between the last frame and this one, as {@code NGX_VK_EVALUATE_DLSSG} does. All that lie
     * between the two take the same images and come in order. The caller orders each after what wrote the images and
     * what reads {@code between} after it, as NGX says nothing of the stages it uses.
     *
     * @param finishedPicture the frame as it is shown, with the view of it that NGX reads
     * @param withoutHud      the same before what stays in place on screen was drawn
     * @param depth           {@code R32_SFLOAT}: reverse-Z, as large as the picture
     * @param motion          where each pixel was in the last frame minus where it is, in UV and without the jitter, of
     *                        the same size
     * @param between         where the result goes: a storage image of the same size and format as the picture
     * @param frameNumber     grows by one per frame
     * @param index           which picture it is, from 1 for the one next to the last frame
     * @param count           how many there are, up to {@link #maxFramesBetween}
     * @param resets          whether the frames before show something else, so that there is nothing in between
     */
    public void evaluate(Feature feature, GpuCommands commands, long finishedPicture, long finishedPictureView,
                         SunflowerImage withoutHud, SunflowerImage depth, SunflowerImage motion,
                         SunflowerImage between, Camera camera, long frameNumber, int index, int count,
                         boolean resets) {
        NgxParameters parameters = feature.parameters();
        try (Arena arena = Arena.ofConfined()) {
            parameters.setPointer("DLSSG.Backbuffer", this.library.imageResource(arena, finishedPictureView,
                    finishedPicture, between.format, between.width, between.height, false));
            parameters.setPointer("DLSSG.MVecs", this.resource(arena, motion, false));
            parameters.setPointer("DLSSG.Depth", this.resource(arena, depth, false));
            parameters.setPointer("DLSSG.HUDLess", this.resource(arena, withoutHud, false));
            parameters.setPointer("DLSSG.UI", MemorySegment.NULL);
            parameters.setPointer("DLSSG.UIAlpha", MemorySegment.NULL);
            parameters.setPointer("DLSSG.BidirectionalDistortionField", MemorySegment.NULL);
            parameters.setPointer("DLSSG.OutputInterpolated", this.resource(arena, between, true));
            parameters.setPointer("DLSSG.OutputReal", MemorySegment.NULL);
            parameters.setPointer("DLSSG.OutputDisableInterpolation", MemorySegment.NULL);

            parameters.setUnsigned("DLSSG.MultiFrameCount", count);
            parameters.setUnsigned("DLSSG.MultiFrameIndex", index);
            parameters.setUnsignedLong("DLSSG.BackbufferFrameID", frameNumber);

            Matrix4f clipToView = camera.viewToClip().invert(new Matrix4f());
            Matrix4f previousClipToClip = camera.clipToPreviousClip().invert(new Matrix4f());
            parameters.setPointer("DLSSG.CameraViewToClip", this.matrix(arena, camera.viewToClip()));
            parameters.setPointer("DLSSG.ClipToCameraView", this.matrix(arena, clipToView));
            parameters.setPointer("DLSSG.ClipToLensClip", this.matrix(arena, new Matrix4f()));
            parameters.setPointer("DLSSG.ClipToPrevClip", this.matrix(arena, camera.clipToPreviousClip()));
            parameters.setPointer("DLSSG.PrevClipToClip", this.matrix(arena, previousClipToClip));
            parameters.setFloat("DLSSG.JitterOffsetX", 0);
            parameters.setFloat("DLSSG.JitterOffsetY", 0);
            // NGX wants pixels of this image, as its programming guide says. Its header speaks of -1 to 1 instead.
            parameters.setFloat("DLSSG.MvecScaleX", motion.width);
            parameters.setFloat("DLSSG.MvecScaleY", motion.height);
            parameters.setFloat("DLSSG.CameraPinholeOffsetX", 0);
            parameters.setFloat("DLSSG.CameraPinholeOffsetY", 0);
            this.set(parameters, "DLSSG.CameraPos", camera.position());
            this.set(parameters, "DLSSG.CameraUp", camera.up());
            this.set(parameters, "DLSSG.CameraRight", camera.right());
            this.set(parameters, "DLSSG.CameraFwd", camera.forward());
            parameters.setFloat("DLSSG.CameraNear", camera.nearDistance());
            parameters.setFloat("DLSSG.CameraFar", camera.farDistance());
            parameters.setFloat("DLSSG.CameraFOV", camera.verticalAngle());
            parameters.setFloat("DLSSG.CameraAspectRatio", camera.aspectRatio());

            parameters.setUnsigned("DLSSG.ColorBuffersHDR",
                    between.format == PixelFormat.RGBA16F ? 1 : 0);
            parameters.setUnsigned("DLSSG.DepthInverted", 1);
            parameters.setUnsigned("DLSSG.CameraMotionIncluded", 1);
            parameters.setUnsigned("DLSSG.Reset", resets ? 1 : 0);
            parameters.setUnsigned("DLSSG.AutomodeOverrideReset", 0);
            parameters.setUnsigned("DLSSG.NotRenderingGameFrames", 0);
            parameters.setUnsigned("DLSSG.OrthoProjection", 0);
            parameters.setFloat("DLSSG.MvecInvalidValue", 0);
            parameters.setUnsigned("DLSSG.MvecDilated", 0);
            parameters.setUnsigned("DLSSG.MenuDetectionEnabled", 0);
            parameters.setFloat("DLSSG.MinRelativeLinearDepthObjectSeparation", MIN_RELATIVE_DEPTH_SEPARATION);
            this.library.evaluateFeature(commands.buffer.address(), feature.handle(), parameters);
        }
    }

    /** Doesn't wait for the GPU, so everything recorded with the feature has to be finished. */
    public void release(Feature feature) {
        try {
            this.library.releaseFeature(feature.handle());
        } finally {
            feature.parameters().close();
        }
    }

    private MemorySegment resource(Arena arena, SunflowerImage image, boolean writes) {
        return this.library.imageResource(arena, image.view, image.handle, image.format, image.width, image.height,
                writes);
    }

    private MemorySegment matrix(Arena arena, Matrix4fc matrix) {
        MemorySegment floats = arena.allocate(JAVA_FLOAT, MATRIX_FLOATS);
        MemorySegment.copy(matrix.get(new float[MATRIX_FLOATS]), 0, floats, JAVA_FLOAT, 0, MATRIX_FLOATS);
        return floats;
    }

    private void set(NgxParameters parameters, String name, Vector3fc vector) {
        parameters.setFloat(name + "X", vector.x());
        parameters.setFloat(name + "Y", vector.y());
        parameters.setFloat(name + "Z", vector.z());
    }
}
