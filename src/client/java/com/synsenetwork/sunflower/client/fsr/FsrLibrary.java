package com.synsenetwork.sunflower.client.fsr;

import com.synsenetwork.sunflower.client.natives.NativeLibrary;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The upscaling part of AMD's FSR API, called through {@code java.lang.foreign}. What answers it here is fsr4up-vk, an
 * independent library for Linux that runs the shaders and the network of AMD's FSR 4.1.2 ({@code nix/fsr4up.nix}).
 *
 * <p>All byte offsets are those of {@code ffx_upscale.h} in the FidelityFX SDK 2.4 on x86-64.
 */
public final class FsrLibrary {
    /** {@code nix/fsr4up.nix} builds the one for Linux. */
    private static final NativeLibrary LIBRARY = new NativeLibrary("FSR 4", "sunflower.fsr4Lib", "SUNFLOWER_FSR4_LIB",
            "amd_fidelityfx_upscaler_vk.so", null);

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

    /** {@code ffxDispatchDescUpscale}. What is left at 0 here, FSR 4 makes no use of. */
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
    private static final long DISPATCH_PRE_EXPOSURE = 404;
    private static final long DISPATCH_RESET = 408;

    private final FfxApi api;

    private FsrLibrary(FfxApi api) {
        this.api = api;
    }

    /** @throws IllegalStateException if the library is missing or lacks a function */
    public static FsrLibrary load() {
        return new FsrLibrary(FfxApi.load(LIBRARY));
    }

    /**
     * An upscaler from one size to another. It takes linear light and reverse-Z depth, and keeps images of its own at
     * the picture's size.
     *
     * @throws IllegalStateException if the device can't run FSR 4, or was created without what it needs
     */
    public MemorySegment createContext(VkDevice device, int renderWidth, int renderHeight, int pictureWidth,
                                       int pictureHeight) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(CREATE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, CREATE_TYPE);
            desc.set(ADDRESS, FfxApi.HEADER_NEXT, this.api.backend(arena, device));
            desc.set(JAVA_INT, CREATE_FLAGS, HIGH_DYNAMIC_RANGE | DEPTH_INVERTED);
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
     *
     * @param color   {@code R16G16B16A16_SFLOAT}: linear light, as traced
     * @param depth   {@code R32_SFLOAT}: reverse-Z, of the same size
     * @param motion  {@code R16G16B16A16_SFLOAT}: where each pixel was in the last frame minus where it is, in UV and
     *                without the jitter
     * @param picture {@code R16G16B16A16_SFLOAT}: where the result goes
     * @param jitterX how far the frame's picture is off where its pixels are, in traced pixels: the opposite of where
     *                the camera rays went through them
     * @param resets  whether the frames before show something else
     */
    public void dispatch(MemorySegment context, VkCommandBuffer cb, SunflowerImage color, SunflowerImage depth,
                         SunflowerImage motion, SunflowerImage picture, float jitterX, float jitterY, boolean resets) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(DISPATCH_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, FfxApi.HEADER_TYPE, DISPATCH_TYPE);
            desc.set(JAVA_LONG, DISPATCH_COMMAND_LIST, cb.address());
            this.describe(desc, DISPATCH_COLOR, color, FfxApi.FORMAT_RGBA16F, FfxApi.USAGE_READ_ONLY);
            this.describe(desc, DISPATCH_DEPTH, depth, FfxApi.FORMAT_R32F, FfxApi.USAGE_READ_ONLY);
            this.describe(desc, DISPATCH_MOTION_VECTORS, motion, FfxApi.FORMAT_RGBA16F, FfxApi.USAGE_READ_ONLY);
            this.describe(desc, DISPATCH_OUTPUT, picture, FfxApi.FORMAT_RGBA16F, FfxApi.USAGE_STORAGE);
            desc.set(JAVA_FLOAT, DISPATCH_JITTER_OFFSET, jitterX);
            desc.set(JAVA_FLOAT, DISPATCH_JITTER_OFFSET + Float.BYTES, jitterY);
            // What turns the motion vectors into traced pixels.
            desc.set(JAVA_FLOAT, DISPATCH_MOTION_VECTOR_SCALE, color.width);
            desc.set(JAVA_FLOAT, DISPATCH_MOTION_VECTOR_SCALE + Float.BYTES, color.height);
            desc.set(JAVA_INT, DISPATCH_RENDER_SIZE, color.width);
            desc.set(JAVA_INT, DISPATCH_RENDER_SIZE + Integer.BYTES, color.height);
            desc.set(JAVA_INT, DISPATCH_UPSCALE_SIZE, picture.width);
            desc.set(JAVA_INT, DISPATCH_UPSCALE_SIZE + Integer.BYTES, picture.height);
            desc.set(JAVA_FLOAT, DISPATCH_PRE_EXPOSURE, 1);
            desc.set(JAVA_BOOLEAN, DISPATCH_RESET, resets);
            this.api.dispatch(context, desc);
        }
    }

    private void describe(MemorySegment desc, long offset, SunflowerImage image, int format, int usage) {
        this.api.describe(desc, offset, image.handle, image.width, image.height, format, usage);
    }
}
