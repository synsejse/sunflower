package com.synsenetwork.sunflower.client.fsr;

import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The upscaling part of AMD's FSR API, called through {@code java.lang.foreign}. What answers it here is fsr4up-vk, an
 * independent library for Linux that runs the shaders and the network of AMD's FSR 4.1.2 ({@code nix/fsr4up.nix}). It
 * stays loaded until the game exits.
 *
 * <p>All byte offsets are those of the FidelityFX SDK 2.4 headers on x86-64 ({@code ffx_api.h}, {@code ffx_api_vk.h},
 * {@code ffx_upscale.h}).
 */
public final class FsrLibrary {
    /** {@code nix/fsr4up.nix} builds it, {@code shell.nix} sets the variable and {@code build.gradle} the property. */
    private static final String PATH_PROPERTY = "sunflower.fsr4Lib";
    private static final String PATH_VARIABLE = "SUNFLOWER_FSR4_LIB";

    /** {@code FFX_API_RETURN_OK} */
    private static final int OK = 0;

    /** {@code ffxApiHeader}, which every struct starts with: what it is, and the next one of a chain. */
    private static final long HEADER_TYPE = 0;
    private static final long HEADER_NEXT = 8;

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

    /** {@code ffxCreateBackendVKDesc} */
    private static final long BACKEND_TYPE = 0x1000003;
    private static final long BACKEND_BYTES = 40;
    private static final long BACKEND_DEVICE = 16;
    private static final long BACKEND_PHYSICAL_DEVICE = 24;
    private static final long BACKEND_GET_DEVICE_PROC_ADDR = 32;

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

    /** {@code FfxApiResource}, with its {@code FfxApiResourceDescription}. */
    private static final long RESOURCE_HANDLE = 0;
    private static final long RESOURCE_TYPE = 8;
    private static final long RESOURCE_FORMAT = 12;
    private static final long RESOURCE_WIDTH = 16;
    private static final long RESOURCE_HEIGHT = 20;
    private static final long RESOURCE_DEPTH = 24;
    private static final long RESOURCE_MIP_COUNT = 28;
    private static final long RESOURCE_USAGE = 36;
    private static final long RESOURCE_STATE = 40;
    /** {@code FFX_API_RESOURCE_TYPE_TEXTURE2D} */
    private static final int TEXTURE_2D = 2;
    /** {@code FFX_API_SURFACE_FORMAT_R16G16B16A16_FLOAT} and {@code _R32_FLOAT} */
    private static final int FORMAT_RGBA16F = 4;
    private static final int FORMAT_R32F = 28;
    /** {@code FFX_API_RESOURCE_USAGE_UAV}: a storage image. */
    private static final int USAGE_STORAGE = 1 << 1;
    /** {@code FFX_API_RESOURCE_STATE_UNORDERED_ACCESS}, which stands for {@code VK_IMAGE_LAYOUT_GENERAL}. */
    private static final int STATE_GENERAL = 1 << 1;

    private final MethodHandle createContext;
    private final MethodHandle destroyContext;
    private final MethodHandle dispatch;

    private FsrLibrary(SymbolLookup symbols) {
        Linker linker = Linker.nativeLinker();
        this.createContext = linker.downcallHandle(symbols.findOrThrow("ffxCreateContext"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
        this.destroyContext = linker.downcallHandle(symbols.findOrThrow("ffxDestroyContext"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        this.dispatch = linker.downcallHandle(symbols.findOrThrow("ffxDispatch"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    }

    /** @throws IllegalStateException if the library is missing or lacks a function */
    public static FsrLibrary load() {
        String path = System.getProperty(PATH_PROPERTY, System.getenv(PATH_VARIABLE));
        if (path == null) {
            throw new IllegalStateException(
                    "Neither -D" + PATH_PROPERTY + " nor " + PATH_VARIABLE + " says where FSR 4 is");
        }

        try {
            return new FsrLibrary(SymbolLookup.libraryLookup(Path.of(path), Arena.global()));
        } catch (RuntimeException e) {
            throw new IllegalStateException("Can't use FSR 4 from " + path, e);
        }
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
            MemorySegment backend = arena.allocate(BACKEND_BYTES, ADDRESS.byteAlignment());
            backend.set(JAVA_LONG, HEADER_TYPE, BACKEND_TYPE);
            backend.set(JAVA_LONG, BACKEND_DEVICE, device.address());
            backend.set(JAVA_LONG, BACKEND_PHYSICAL_DEVICE, device.getPhysicalDevice().address());
            backend.set(JAVA_LONG, BACKEND_GET_DEVICE_PROC_ADDR, device.getCapabilities().vkGetDeviceProcAddr);

            // The allocation and message callbacks stay null: the library uses its own memory, and logs to stderr.
            MemorySegment desc = arena.allocate(CREATE_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, HEADER_TYPE, CREATE_TYPE);
            desc.set(ADDRESS, HEADER_NEXT, backend);
            desc.set(JAVA_INT, CREATE_FLAGS, HIGH_DYNAMIC_RANGE | DEPTH_INVERTED);
            desc.set(JAVA_INT, CREATE_MAX_RENDER_SIZE, renderWidth);
            desc.set(JAVA_INT, CREATE_MAX_RENDER_SIZE + Integer.BYTES, renderHeight);
            desc.set(JAVA_INT, CREATE_MAX_UPSCALE_SIZE, pictureWidth);
            desc.set(JAVA_INT, CREATE_MAX_UPSCALE_SIZE + Integer.BYTES, pictureHeight);

            MemorySegment pContext = arena.allocate(ADDRESS);
            this.check((int) this.createContext.invokeExact(pContext, desc, MemorySegment.NULL), "ffxCreateContext");
            return pContext.get(ADDRESS, 0);
        } catch (Throwable e) {
            throw this.failure("ffxCreateContext", e);
        }
    }

    /** Doesn't wait for the GPU, so everything recorded with the context has to be finished. */
    public void destroyContext(MemorySegment context) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pContext = arena.allocate(ADDRESS);
            pContext.set(ADDRESS, 0, context);
            this.check((int) this.destroyContext.invokeExact(pContext, MemorySegment.NULL), "ffxDestroyContext");
        } catch (Throwable e) {
            throw this.failure("ffxDestroyContext", e);
        }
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
            desc.set(JAVA_LONG, HEADER_TYPE, DISPATCH_TYPE);
            desc.set(JAVA_LONG, DISPATCH_COMMAND_LIST, cb.address());
            this.describe(desc, DISPATCH_COLOR, color, FORMAT_RGBA16F, 0);
            this.describe(desc, DISPATCH_DEPTH, depth, FORMAT_R32F, 0);
            this.describe(desc, DISPATCH_MOTION_VECTORS, motion, FORMAT_RGBA16F, 0);
            this.describe(desc, DISPATCH_OUTPUT, picture, FORMAT_RGBA16F, USAGE_STORAGE);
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

            MemorySegment pContext = arena.allocate(ADDRESS);
            pContext.set(ADDRESS, 0, context);
            this.check((int) this.dispatch.invokeExact(pContext, desc), "ffxDispatch");
        } catch (Throwable e) {
            throw this.failure("ffxDispatch", e);
        }
    }

    private void describe(MemorySegment desc, long offset, SunflowerImage image, int format, int usage) {
        desc.set(JAVA_LONG, offset + RESOURCE_HANDLE, image.handle);
        desc.set(JAVA_INT, offset + RESOURCE_TYPE, TEXTURE_2D);
        desc.set(JAVA_INT, offset + RESOURCE_FORMAT, format);
        desc.set(JAVA_INT, offset + RESOURCE_WIDTH, image.width);
        desc.set(JAVA_INT, offset + RESOURCE_HEIGHT, image.height);
        desc.set(JAVA_INT, offset + RESOURCE_DEPTH, 1);
        desc.set(JAVA_INT, offset + RESOURCE_MIP_COUNT, 1);
        desc.set(JAVA_INT, offset + RESOURCE_USAGE, usage);
        desc.set(JAVA_INT, offset + RESOURCE_STATE, STATE_GENERAL);
    }

    private void check(int result, String function) {
        if (result != OK) {
            throw new IllegalStateException("FSR's " + function + " returned " + result);
        }
    }

    /** Method handles declare {@code Throwable}, though only our own checks and the JVM itself throw here. */
    private RuntimeException failure(String function, Throwable cause) {
        return cause instanceof RuntimeException e ? e : new IllegalStateException("Calling FSR's " + function, cause);
    }
}
