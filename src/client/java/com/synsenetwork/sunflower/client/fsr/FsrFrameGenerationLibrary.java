package com.synsenetwork.sunflower.client.fsr;

import com.synsenetwork.sunflower.client.gpu.ColorSpace;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.natives.NativeLibrary;
import org.joml.Vector3fc;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The frame generation part of AMD's FSR API, called through {@code java.lang.foreign}, for one generation of FSR. On
 * Windows AMD's own library answers it, which holds both. On Linux FSR 4 is fsr4fg-vk, an independent library that
 * runs the shaders and the network of AMD's FSR Frame Generation 4.0.2 ({@code nix/linux/fsr4fg.nix}), and FSR 3.1 is
 * AMD's own code ({@code nix/linux/fsr3.nix}). It only makes the picture between two frames: showing it is up to the
 * caller.
 *
 * <p>All byte offsets are those of {@code ffx_framegeneration.h} in the FidelityFX SDK 2.4 on x86-64.
 */
public final class FsrFrameGenerationLibrary {
    private static final NativeLibrary FSR_4 = new NativeLibrary("FSR 4 frame generation",
            "amd_fidelityfx_framegeneration_vk.so", "amd_fidelityfx_framegeneration_vk.dll");
    /** On Linux the library of {@code FsrLibrary}, which holds both effects. */
    private static final NativeLibrary FSR_3 = new NativeLibrary("FSR 3.1 frame generation",
            "amd_fidelityfx_vk.so", "amd_fidelityfx_framegeneration_vk.dll");

    /** {@code FFX_FRAMEGENERATION_VERSION} */
    private static final FfxApi.HeaderVersion HEADER = new FfxApi.HeaderVersion(0x2000e, 4, 0, 2);

    /** {@code ffxCreateContextDescFrameGeneration} */
    private static final long CREATE_TYPE = 0x20001;
    private static final long CREATE_BYTES = 40;
    private static final long CREATE_FLAGS = 16;
    private static final long CREATE_DISPLAY_SIZE = 20;
    private static final long CREATE_MAX_RENDER_SIZE = 28;
    private static final long CREATE_BACK_BUFFER_FORMAT = 36;
    /** {@code FFX_FRAMEGENERATION_ENABLE_DEPTH_INVERTED}: reverse-Z. */
    private static final int DEPTH_INVERTED = 1 << 3;
    /** {@code FFX_FRAMEGENERATION_ENABLE_HIGH_DYNAMIC_RANGE}: the pictures are encoded for an HDR display. */
    private static final int HIGH_DYNAMIC_RANGE = 1 << 5;

    /** {@code ffxCreateContextDescFrameGenerationHudless}: the context is going to get pictures without the HUD. */
    private static final long HUDLESS_TYPE = 0x20009;
    private static final long HUDLESS_BYTES = 24;
    private static final long HUDLESS_FORMAT = 16;

    /** {@code ffxConfigureDescFrameGeneration}. The swapchain and callbacks stay null, as we present ourselves. */
    private static final long CONFIGURE_TYPE = 0x20002;
    private static final long CONFIGURE_BYTES = 144;
    private static final long CONFIGURE_ENABLED = 56;
    private static final long CONFIGURE_HUDLESS_COLOR = 64;
    private static final long CONFIGURE_FLAGS = 112;
    private static final long CONFIGURE_GENERATION_RECT = 120;
    private static final long CONFIGURE_FRAME_ID = 136;
    /** {@code FFX_FRAMEGENERATION_FLAG_NO_SWAPCHAIN_CONTEXT_NOTIFY}. AMD's library wants a swapchain or this. */
    private static final int WITHOUT_SWAPCHAIN = 1 << 3;

    /** {@code ffxDispatchDescFrameGenerationPrepareV2}. What is left at 0 here, the library makes no use of. */
    private static final long PREPARE_TYPE = 0x2000c;
    private static final long PREPARE_BYTES = 232;
    private static final long PREPARE_FRAME_ID = 16;
    private static final long PREPARE_COMMAND_LIST = 32;
    private static final long PREPARE_RENDER_SIZE = 40;
    private static final long PREPARE_MOTION_VECTOR_SCALE = 56;
    private static final long PREPARE_FRAME_TIME_DELTA = 64;
    private static final long PREPARE_RESET = 68;
    private static final long PREPARE_CAMERA_NEAR = 72;
    private static final long PREPARE_CAMERA_FAR = 76;
    private static final long PREPARE_CAMERA_FOV = 80;
    private static final long PREPARE_VIEW_SPACE_TO_METERS = 84;
    private static final long PREPARE_DEPTH = 88;
    private static final long PREPARE_MOTION_VECTORS = 136;
    private static final long PREPARE_CAMERA_POSITION = 184;
    private static final long PREPARE_CAMERA_UP = 196;
    private static final long PREPARE_CAMERA_RIGHT = 208;
    private static final long PREPARE_CAMERA_FORWARD = 220;

    /** {@code ffxDispatchDescFrameGeneration}. */
    private static final long GENERATE_TYPE = 0x20003;
    private static final long GENERATE_BYTES = 312;
    private static final long GENERATE_COMMAND_LIST = 16;
    private static final long GENERATE_PRESENT_COLOR = 24;
    private static final long GENERATE_OUTPUTS = 72;
    private static final long GENERATE_FRAME_COUNT = 264;
    private static final long GENERATE_RESET = 268;
    private static final long GENERATE_TRANSFER_FUNCTION = 272;
    /** After the darkest that the display shows, which stays 0. */
    private static final long GENERATE_MAX_LUMINANCE = 280;
    private static final long GENERATE_GENERATION_RECT = 284;
    private static final long GENERATE_FRAME_ID = 304;
    /** {@code FfxApiBackbufferTransferFunction}. 0, which the descriptor starts with, is sRGB. */
    private static final int TRANSFER_PQ = 1;
    private static final int TRANSFER_SCRGB = 2;

    /** {@code FfxApiRect2D}, after its left and top edge. */
    private static final long RECT_WIDTH = 8;
    private static final long RECT_HEIGHT = 12;

    /**
     * Where a frame was seen from, in any space that stays the same from frame to frame. The projection is that of the
     * depth: vanilla's, with its planes at these distances.
     *
     * @param up            towards row 0 of the images
     * @param verticalAngle of the whole picture, in radians
     */
    public record Camera(Vector3fc position, Vector3fc right, Vector3fc up, Vector3fc forward, float nearDistance,
                         float farDistance, float verticalAngle) {
    }

    private final FfxApi api;
    private final FfxDevice device;
    private final FfxApi.EffectVersion effect;

    private FsrFrameGenerationLibrary(FfxApi api, FsrVersion version, FfxDevice device) {
        this.api = api;
        this.device = device;
        this.effect = api.selectVersion(CREATE_TYPE, device, version);
    }

    /** @throws IllegalStateException if the library is missing, lacks a function, or has no such FSR for the device */
    public static FsrFrameGenerationLibrary load(FsrVersion version, Gpu gpu) {
        return new FsrFrameGenerationLibrary(FfxApi.load(version == FsrVersion.FSR_4 ? FSR_4 : FSR_3), version,
                new FfxDevice(gpu));
    }

    /** The frame generation that the library has for this device, as it names it. */
    public String effectVersion() {
        return this.effect.name();
    }

    /**
     * What makes pictures of one size from frames traced at another. It keeps the last picture and images of its own.
     *
     * @param pictureFormat Vulkan's, of all three pictures: {@code R8G8B8A8_UNORM} with sRGB values like vanilla's
     *                      main target, or {@code R16G16B16A16_SFLOAT} as an HDR display takes them
     * @throws IllegalStateException if the device can't run it, or was created without what it needs
     */
    public MemorySegment createContext(int tracedWidth, int tracedHeight, int pictureWidth, int pictureHeight,
                                       PixelFormat pictureFormat) {
        int format = this.ffxFormat(pictureFormat);
        boolean hdr = format == FfxApi.FORMAT_RGBA16F;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment withoutHud = arena.allocate(HUDLESS_BYTES, ADDRESS.byteAlignment());
            withoutHud.set(JAVA_LONG, FfxApi.HEADER_TYPE, HUDLESS_TYPE);
            withoutHud.set(ADDRESS, FfxApi.HEADER_NEXT,
                    this.api.backend(arena, this.device, HEADER, this.effect.id()));
            withoutHud.set(JAVA_INT, HUDLESS_FORMAT, format);

            MemorySegment desc = arena.allocate(CREATE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, CREATE_TYPE);
            desc.set(ADDRESS, FfxApi.HEADER_NEXT, withoutHud);
            desc.set(JAVA_INT, CREATE_FLAGS, DEPTH_INVERTED | (hdr ? HIGH_DYNAMIC_RANGE : 0));
            desc.set(JAVA_INT, CREATE_DISPLAY_SIZE, pictureWidth);
            desc.set(JAVA_INT, CREATE_DISPLAY_SIZE + Integer.BYTES, pictureHeight);
            desc.set(JAVA_INT, CREATE_MAX_RENDER_SIZE, tracedWidth);
            desc.set(JAVA_INT, CREATE_MAX_RENDER_SIZE + Integer.BYTES, tracedHeight);
            desc.set(JAVA_INT, CREATE_BACK_BUFFER_FORMAT, format);
            return this.api.createContext(desc);
        }
    }

    /** Doesn't wait for the GPU, so everything recorded with the context has to be finished. */
    public void destroyContext(MemorySegment context) {
        this.api.destroyContext(context);
    }

    /**
     * Starts a frame, before {@link #prepare}. The network only looks at the picture without the HUD, and takes the
     * HUD from where the finished picture differs.
     *
     * @param withoutHud the image that holds the frame before its HUD is drawn, by the time of {@link #generate}
     */
    public void configure(MemorySegment context, long frameNumber, SunflowerImage withoutHud) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(CONFIGURE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, CONFIGURE_TYPE);
            desc.set(JAVA_BOOLEAN, CONFIGURE_ENABLED, true);
            desc.set(JAVA_INT, CONFIGURE_FLAGS, WITHOUT_SWAPCHAIN);
            this.wholePicture(desc, CONFIGURE_GENERATION_RECT, withoutHud);
            this.api.describe(desc, CONFIGURE_HUDLESS_COLOR, withoutHud.handle, withoutHud.width, withoutHud.height,
                    this.ffxFormat(withoutHud.format), FfxApi.USAGE_READ_ONLY);
            desc.set(JAVA_LONG, CONFIGURE_FRAME_ID, frameNumber);
            this.api.configure(context, desc);
        }
    }

    /**
     * Records the first half of a frame: what moved where since the last one. {@link #generate} has to follow with the
     * same number, which grows by one per frame. The library orders the commands after its own and after dispatches
     * and transfers, and leaves the images in {@code VK_IMAGE_LAYOUT_GENERAL}.
     *
     * @param depth   {@code R32_SFLOAT}: reverse-Z
     * @param motion  Two or four FP16 channels, where each pixel was in the last frame minus where it is, in UV and
     *                without the jitter, of the same size
     * @param frameMs milliseconds since the frame before
     * @param resets  whether the frames before show something else
     */
    public void prepare(MemorySegment context, GpuCommands commands, long frameNumber, SunflowerImage depth,
                        SunflowerImage motion, Camera camera, float frameMs, boolean resets) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(PREPARE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, PREPARE_TYPE);
            desc.set(JAVA_LONG, PREPARE_FRAME_ID, frameNumber);
            desc.set(JAVA_LONG, PREPARE_COMMAND_LIST, commands.buffer.address());
            desc.set(JAVA_INT, PREPARE_RENDER_SIZE, depth.width);
            desc.set(JAVA_INT, PREPARE_RENDER_SIZE + Integer.BYTES, depth.height);
            // What turns the motion vectors into pixels.
            desc.set(JAVA_FLOAT, PREPARE_MOTION_VECTOR_SCALE, depth.width);
            desc.set(JAVA_FLOAT, PREPARE_MOTION_VECTOR_SCALE + Float.BYTES, depth.height);
            desc.set(JAVA_FLOAT, PREPARE_FRAME_TIME_DELTA, frameMs);
            desc.set(JAVA_BOOLEAN, PREPARE_RESET, resets);
            desc.set(JAVA_FLOAT, PREPARE_CAMERA_NEAR, camera.nearDistance());
            desc.set(JAVA_FLOAT, PREPARE_CAMERA_FAR, camera.farDistance());
            desc.set(JAVA_FLOAT, PREPARE_CAMERA_FOV, camera.verticalAngle());
            desc.set(JAVA_FLOAT, PREPARE_VIEW_SPACE_TO_METERS, 1);
            this.api.describe(desc, PREPARE_DEPTH, depth.handle, depth.width, depth.height, FfxApi.FORMAT_R32F,
                    FfxApi.USAGE_READ_ONLY);
            this.api.describe(desc, PREPARE_MOTION_VECTORS, motion.handle, motion.width, motion.height,
                    motion.format == PixelFormat.RG16F ? FfxApi.FORMAT_RG16F : FfxApi.FORMAT_RGBA16F,
                    FfxApi.USAGE_READ_ONLY);
            this.set(desc, PREPARE_CAMERA_POSITION, camera.position());
            this.set(desc, PREPARE_CAMERA_UP, camera.up());
            this.set(desc, PREPARE_CAMERA_RIGHT, camera.right());
            this.set(desc, PREPARE_CAMERA_FORWARD, camera.forward());
            this.api.dispatch(context, desc);
        }
    }

    /** FSR's name for the Vulkan format of a picture, of which there are two. */
    private int ffxFormat(PixelFormat pictureFormat) {
        return pictureFormat == PixelFormat.RGBA16F ? FfxApi.FORMAT_RGBA16F : FfxApi.FORMAT_RGBA8;
    }

    /**
     * Records the second half: the picture halfway between the last frame and this one. It reads the image given to
     * {@link #configure} too.
     *
     * @param finishedPicture the frame as it is shown, an image as large as {@code between} and of its format
     * @param between         where the result goes, in the format that the context was made for
     * @param colorSpace      how FP16 pictures are encoded
     * @param peakNits        the brightest that an HDR display can show
     * @param resets          whether the frames before show something else, so that there is nothing in between
     */
    public void generate(MemorySegment context, GpuCommands commands, long frameNumber, ImageView finishedPicture,
                         SunflowerImage between, ColorSpace colorSpace, int peakNits, boolean resets) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(GENERATE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, GENERATE_TYPE);
            desc.set(JAVA_LONG, GENERATE_COMMAND_LIST, commands.buffer.address());
            int format = this.ffxFormat(between.format);
            if (format == FfxApi.FORMAT_RGBA16F) {
                desc.set(JAVA_INT, GENERATE_TRANSFER_FUNCTION,
                        colorSpace == ColorSpace.HDR10 ? TRANSFER_PQ : TRANSFER_SCRGB);
                desc.set(JAVA_FLOAT, GENERATE_MAX_LUMINANCE, peakNits);
            }
            this.api.describe(desc, GENERATE_PRESENT_COLOR, finishedPicture.image(), finishedPicture.width(),
                    finishedPicture.height(), format, FfxApi.USAGE_READ_ONLY);
            this.api.describe(desc, GENERATE_OUTPUTS, between.handle, between.width, between.height,
                    format, FfxApi.USAGE_STORAGE);
            desc.set(JAVA_INT, GENERATE_FRAME_COUNT, 1);
            desc.set(JAVA_BOOLEAN, GENERATE_RESET, resets);
            this.wholePicture(desc, GENERATE_GENERATION_RECT, between);
            desc.set(JAVA_LONG, GENERATE_FRAME_ID, frameNumber);
            this.api.dispatch(context, desc);
        }
    }

    /** FSR 3.1 takes an empty rectangle for no picture at all, where FSR 4 takes it for the whole one. */
    private void wholePicture(MemorySegment desc, long rectOffset, SunflowerImage picture) {
        desc.set(JAVA_INT, rectOffset + RECT_WIDTH, picture.width);
        desc.set(JAVA_INT, rectOffset + RECT_HEIGHT, picture.height);
    }

    private void set(MemorySegment desc, long offset, Vector3fc vector) {
        desc.set(JAVA_FLOAT, offset, vector.x());
        desc.set(JAVA_FLOAT, offset + Float.BYTES, vector.y());
        desc.set(JAVA_FLOAT, offset + 2 * Float.BYTES, vector.z());
    }
}
