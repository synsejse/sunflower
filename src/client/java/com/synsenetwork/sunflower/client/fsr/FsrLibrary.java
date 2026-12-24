package com.synsenetwork.sunflower.client.fsr;

import com.synsenetwork.sunflower.client.natives.NativeLibrary;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The upscaling part of AMD's FSR API, called through {@code java.lang.foreign}, for one generation of FSR. On Windows
 * AMD's own library answers it, which holds both. On Linux FSR 4 is fsr4up-vk, an independent library that runs the
 * shaders and the network of AMD's FSR 4.1.2 ({@code nix/linux/fsr4up.nix}), and FSR 3.1 is AMD's own code
 * ({@code nix/linux/fsr3.nix}).
 *
 * <p>All byte offsets are those of {@code ffx_upscale.h} in the FidelityFX SDK 2.4 on x86-64.
 */
public final class FsrLibrary {
    private static final NativeLibrary FSR_4 = new NativeLibrary("FSR 4", "amd_fidelityfx_upscaler_vk.so",
            "amd_fidelityfx_upscaler_vk.dll");
    private static final NativeLibrary FSR_3 = new NativeLibrary("FSR 3.1", "amd_fidelityfx_vk.so",
            "amd_fidelityfx_upscaler_vk.dll");

    /** {@code FFX_UPSCALER_VERSION} */
    private static final FfxApi.HeaderVersion HEADER = new FfxApi.HeaderVersion(0x1000b, 4, 1, 2);

    /** {@code ffxCreateContextDescUpscale} */
    private static final long CREATE_TYPE = 0x10000;
    private static final long CREATE_BYTES = 48;
    private static final long CREATE_FLAGS = 16;
    private static final long CREATE_MAX_RENDER_SIZE = 20;
    private static final long CREATE_MAX_UPSCALE_SIZE = 28;
    /** {@code FFX_UPSCALE_ENABLE_HIGH_DYNAMIC_RANGE}: the colours are linear light without an upper limit. */
    private static final int HIGH_DYNAMIC_RANGE = 1;
    /** {@code FFX_UPSCALE_ENABLE_DEPTH_INVERTED}: reverse-Z. */
    private static final int DEPTH_INVERTED = 1 << 3;
    /**
     * {@code FFX_UPSCALE_ENABLE_AUTO_EXPOSURE}: it works out how bright the frame is by itself. Without that, FSR 3.1's
     * thresholds don't fit, and what FSR 4 makes of our light shimmers more in motion.
     */
    private static final int AUTO_EXPOSURE = 1 << 5;

    /**
     * {@code ffxDispatchDescUpscale}. The two masks stay empty, as the exposure does with {@link #AUTO_EXPOSURE}, and
     * there is no sharpening.
     */
    private static final long DISPATCH_TYPE = 0x10001;
    private static final long DISPATCH_BYTES = 432;
    private static final long DISPATCH_COMMAND_LIST = 16;
    private static final long DISPATCH_COLOR = 24;
    private static final long DISPATCH_DEPTH = 72;
    private static final long DISPATCH_MOTION_VECTORS = 120;
    private static final long DISPATCH_OUTPUT = 312;
    private static final long DISPATCH_JITTER_OFFSET = 360;
    private static final long DISPATCH_MOTION_VECTOR_SCALE = 368;
    private static final long DISPATCH_RENDER_SIZE = 376;
    private static final long DISPATCH_UPSCALE_SIZE = 384;
    private static final long DISPATCH_FRAME_TIME_DELTA = 400;
    private static final long DISPATCH_PRE_EXPOSURE = 404;
    private static final long DISPATCH_RESET = 408;
    private static final long DISPATCH_CAMERA_NEAR = 412;
    private static final long DISPATCH_CAMERA_FAR = 416;
    private static final long DISPATCH_CAMERA_FOV = 420;
    private static final long DISPATCH_VIEW_SPACE_TO_METERS = 424;

    /**
     * What one frame is upscaled from.
     *
     * @param color         {@code R16G16B16A16_SFLOAT}: linear light, as traced
     * @param depth         {@code R32_SFLOAT}: reverse-Z, of the same size
     * @param motion        {@code R16G16B16A16_SFLOAT}: where each pixel was in the last frame minus where it is, in UV
     *                      and without the jitter
     * @param picture       {@code R16G16B16A16_SFLOAT}: where the result goes
     * @param jitterX       how far the frame's picture is off where its pixels are, in traced pixels: the opposite of
     *                      where the camera rays went through them
     * @param nearDistance  of the projection that the depth is from, as the far one
     * @param verticalAngle of the whole traced picture, in radians
     * @param frameMs       milliseconds since the frame before
     * @param resets        whether the frames before show something else
     */
    public record Frame(SunflowerImage color, SunflowerImage depth, SunflowerImage motion, SunflowerImage picture,
                        float jitterX, float jitterY, float nearDistance, float farDistance, float verticalAngle,
                        float frameMs, boolean resets) {
    }

    private final FfxApi api;
    private final FfxDevice device;
    private final FfxApi.EffectVersion effect;

    private FsrLibrary(FfxApi api, FsrVersion version, FfxDevice device) {
        this.api = api;
        this.device = device;
        this.effect = api.selectVersion(CREATE_TYPE, device, version);
    }

    /** @throws IllegalStateException if the library is missing, lacks a function, or has no such FSR for the device */
    public static FsrLibrary load(FsrVersion version, SunflowerVulkanContext ctx) {
        return new FsrLibrary(FfxApi.load(version == FsrVersion.FSR_4 ? FSR_4 : FSR_3), version,
                new FfxDevice(ctx));
    }

    /** The upscaler that the library has for this device, as it names it. */
    public String effectVersion() {
        return this.effect.name();
    }

    /**
     * An upscaler from one size to another. It takes linear light and reverse-Z depth, and keeps images of its own at
     * the picture's size.
     *
     * @throws IllegalStateException if the device can't run it, or was created without what it needs
     */
    public MemorySegment createContext(int renderWidth, int renderHeight, int pictureWidth, int pictureHeight) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(CREATE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, CREATE_TYPE);
            desc.set(ADDRESS, FfxApi.HEADER_NEXT, this.api.backend(arena, this.device, HEADER, this.effect.id()));
            desc.set(JAVA_INT, CREATE_FLAGS, HIGH_DYNAMIC_RANGE | DEPTH_INVERTED | AUTO_EXPOSURE);
            desc.set(JAVA_INT, CREATE_MAX_RENDER_SIZE, renderWidth);
            desc.set(JAVA_INT, CREATE_MAX_RENDER_SIZE + Integer.BYTES, renderHeight);
            desc.set(JAVA_INT, CREATE_MAX_UPSCALE_SIZE, pictureWidth);
            desc.set(JAVA_INT, CREATE_MAX_UPSCALE_SIZE + Integer.BYTES, pictureHeight);
            return this.api.createContext(desc);
        }
    }

    /** Doesn't wait for the GPU, so everything recorded with the context has to be finished. */
    public void destroyContext(MemorySegment context) {
        this.api.destroyContext(context);
    }

    /**
     * Records the upscaling of one frame. The library orders it after everything recorded before and leaves the images
     * in {@code VK_IMAGE_LAYOUT_GENERAL}, but binds pipelines and descriptor sets of its own.
     */
    public void dispatch(MemorySegment context, VkCommandBuffer cb, Frame frame) {
        SunflowerImage color = frame.color();
        SunflowerImage picture = frame.picture();

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(DISPATCH_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, DISPATCH_TYPE);
            desc.set(JAVA_LONG, DISPATCH_COMMAND_LIST, cb.address());
            this.describe(desc, DISPATCH_COLOR, color, FfxApi.FORMAT_RGBA16F, FfxApi.USAGE_READ_ONLY);
            this.describe(desc, DISPATCH_DEPTH, frame.depth(), FfxApi.FORMAT_R32F, FfxApi.USAGE_READ_ONLY);
            this.describe(desc, DISPATCH_MOTION_VECTORS, frame.motion(), FfxApi.FORMAT_RGBA16F,
                    FfxApi.USAGE_READ_ONLY);
            this.describe(desc, DISPATCH_OUTPUT, picture, FfxApi.FORMAT_RGBA16F, FfxApi.USAGE_STORAGE);
            desc.set(JAVA_FLOAT, DISPATCH_JITTER_OFFSET, frame.jitterX());
            desc.set(JAVA_FLOAT, DISPATCH_JITTER_OFFSET + Float.BYTES, frame.jitterY());
            // What turns the motion vectors into traced pixels.
            desc.set(JAVA_FLOAT, DISPATCH_MOTION_VECTOR_SCALE, color.width);
            desc.set(JAVA_FLOAT, DISPATCH_MOTION_VECTOR_SCALE + Float.BYTES, color.height);
            desc.set(JAVA_INT, DISPATCH_RENDER_SIZE, color.width);
            desc.set(JAVA_INT, DISPATCH_RENDER_SIZE + Integer.BYTES, color.height);
            desc.set(JAVA_INT, DISPATCH_UPSCALE_SIZE, picture.width);
            desc.set(JAVA_INT, DISPATCH_UPSCALE_SIZE + Integer.BYTES, picture.height);
            desc.set(JAVA_FLOAT, DISPATCH_FRAME_TIME_DELTA, frame.frameMs());
            desc.set(JAVA_FLOAT, DISPATCH_PRE_EXPOSURE, 1);
            desc.set(JAVA_BOOLEAN, DISPATCH_RESET, frame.resets());
            desc.set(JAVA_FLOAT, DISPATCH_CAMERA_NEAR, frame.nearDistance());
            desc.set(JAVA_FLOAT, DISPATCH_CAMERA_FAR, frame.farDistance());
            desc.set(JAVA_FLOAT, DISPATCH_CAMERA_FOV, frame.verticalAngle());
            desc.set(JAVA_FLOAT, DISPATCH_VIEW_SPACE_TO_METERS, 1);
            this.api.dispatch(context, desc);
        }
    }

    private void describe(MemorySegment desc, long offset, SunflowerImage image, int format, int usage) {
        this.api.describe(desc, offset, image.handle, image.width, image.height, format, usage);
    }
}
