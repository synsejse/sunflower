package com.synsenetwork.sunflower.client.fsr;

import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The entry points of one library that answers AMD's FSR API, and the structs that all of its effects share. Each
 * effect comes as a library of its own with the same entry points. It stays loaded until the game exits.
 *
 * <p>All byte offsets are those of the FidelityFX SDK 2.4 headers on x86-64 ({@code ffx_api.h},
 * {@code ffx_api_types.h}, {@code ffx_api_vk.h}).
 */
final class FfxApi {
    /** {@code FFX_API_RETURN_OK} */
    private static final int OK = 0;

    /** {@code ffxApiHeader}, which every struct starts with: what it is, and the next one of a chain. */
    static final long HEADER_TYPE = 0;
    static final long HEADER_NEXT = 8;

    /** {@code ffxCreateBackendVKDesc} */
    private static final long BACKEND_TYPE = 0x1000003;
    private static final long BACKEND_BYTES = 40;
    private static final long BACKEND_DEVICE = 16;
    private static final long BACKEND_PHYSICAL_DEVICE = 24;
    private static final long BACKEND_GET_DEVICE_PROC_ADDR = 32;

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
    /** {@code FFX_API_SURFACE_FORMAT_R16G16B16A16_FLOAT}, {@code _R8G8B8A8_UNORM} and {@code _R32_FLOAT} */
    static final int FORMAT_RGBA16F = 4;
    static final int FORMAT_RGBA8 = 10;
    static final int FORMAT_R32F = 28;
    /** {@code FFX_API_RESOURCE_USAGE_READ_ONLY} and {@code _UAV}: a storage image. */
    static final int USAGE_READ_ONLY = 0;
    static final int USAGE_STORAGE = 1 << 1;
    /** {@code FFX_API_RESOURCE_STATE_UNORDERED_ACCESS}, which stands for {@code VK_IMAGE_LAYOUT_GENERAL}. */
    private static final int STATE_GENERAL = 1 << 1;

    private final String name;
    private final MethodHandle createContext;
    private final MethodHandle destroyContext;
    private final MethodHandle configure;
    private final MethodHandle dispatch;

    private FfxApi(String name, SymbolLookup symbols) {
        Linker linker = Linker.nativeLinker();
        this.name = name;
        this.createContext = linker.downcallHandle(symbols.findOrThrow("ffxCreateContext"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
        this.destroyContext = linker.downcallHandle(symbols.findOrThrow("ffxDestroyContext"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        this.configure = linker.downcallHandle(symbols.findOrThrow("ffxConfigure"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        this.dispatch = linker.downcallHandle(symbols.findOrThrow("ffxDispatch"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    }

    /**
     * @param name what the library does, for messages
     * @throws IllegalStateException if the library is missing or lacks a function
     */
    static FfxApi load(String name, String pathProperty, String pathVariable) {
        String path = System.getProperty(pathProperty, System.getenv(pathVariable));
        if (path == null) {
            throw new IllegalStateException(
                    "Neither -D" + pathProperty + " nor " + pathVariable + " says where " + name + " is");
        }

        try {
            return new FfxApi(name, SymbolLookup.libraryLookup(Path.of(path), Arena.global()));
        } catch (RuntimeException e) {
            throw new IllegalStateException("Can't use " + name + " from " + path, e);
        }
    }

    /** The device for the end of the chain of structs that describes a new context. */
    MemorySegment backend(Arena arena, VkDevice device) {
        MemorySegment backend = arena.allocate(BACKEND_BYTES, ADDRESS.byteAlignment());
        backend.set(JAVA_LONG, HEADER_TYPE, BACKEND_TYPE);
        backend.set(JAVA_LONG, BACKEND_DEVICE, device.address());
        backend.set(JAVA_LONG, BACKEND_PHYSICAL_DEVICE, device.getPhysicalDevice().address());
        backend.set(JAVA_LONG, BACKEND_GET_DEVICE_PROC_ADDR, device.getCapabilities().vkGetDeviceProcAddr);
        return backend;
    }

    /**
     * The allocation and message callbacks stay null: the library uses its own memory, and logs to stderr.
     *
     * @throws IllegalStateException if the device can't run the effect, or was created without what it needs
     */
    MemorySegment createContext(MemorySegment desc) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pContext = arena.allocate(ADDRESS);
            this.check((int) this.createContext.invokeExact(pContext, desc, MemorySegment.NULL), "ffxCreateContext");
            return pContext.get(ADDRESS, 0);
        } catch (Throwable e) {
            throw this.failure("ffxCreateContext", e);
        }
    }

    /** Doesn't wait for the GPU, so everything recorded with the context has to be finished. */
    void destroyContext(MemorySegment context) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pContext = arena.allocate(ADDRESS);
            pContext.set(ADDRESS, 0, context);
            this.check((int) this.destroyContext.invokeExact(pContext, MemorySegment.NULL), "ffxDestroyContext");
        } catch (Throwable e) {
            throw this.failure("ffxDestroyContext", e);
        }
    }

    void configure(MemorySegment context, MemorySegment desc) {
        this.call(this.configure, "ffxConfigure", context, desc);
    }

    /** Records commands. The library binds pipelines and descriptor sets of its own. */
    void dispatch(MemorySegment context, MemorySegment desc) {
        this.call(this.dispatch, "ffxDispatch", context, desc);
    }

    /** Fills in an {@code FfxApiResource} for a 2D image in {@code VK_IMAGE_LAYOUT_GENERAL}. */
    void describe(MemorySegment desc, long offset, long image, int width, int height, int format, int usage) {
        desc.set(JAVA_LONG, offset + RESOURCE_HANDLE, image);
        desc.set(JAVA_INT, offset + RESOURCE_TYPE, TEXTURE_2D);
        desc.set(JAVA_INT, offset + RESOURCE_FORMAT, format);
        desc.set(JAVA_INT, offset + RESOURCE_WIDTH, width);
        desc.set(JAVA_INT, offset + RESOURCE_HEIGHT, height);
        desc.set(JAVA_INT, offset + RESOURCE_DEPTH, 1);
        desc.set(JAVA_INT, offset + RESOURCE_MIP_COUNT, 1);
        desc.set(JAVA_INT, offset + RESOURCE_USAGE, usage);
        desc.set(JAVA_INT, offset + RESOURCE_STATE, STATE_GENERAL);
    }

    private void call(MethodHandle function, String functionName, MemorySegment context, MemorySegment desc) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pContext = arena.allocate(ADDRESS);
            pContext.set(ADDRESS, 0, context);
            this.check((int) function.invokeExact(pContext, desc), functionName);
        } catch (Throwable e) {
            throw this.failure(functionName, e);
        }
    }

    private void check(int result, String function) {
        if (result != OK) {
            throw new IllegalStateException(this.name + "'s " + function + " returned " + result);
        }
    }

    /** Method handles declare {@code Throwable}, though only our own checks and the JVM itself throw here. */
    private RuntimeException failure(String function, Throwable cause) {
        return cause instanceof RuntimeException e
                ? e
                : new IllegalStateException("Calling " + this.name + "'s " + function, cause);
    }
}
