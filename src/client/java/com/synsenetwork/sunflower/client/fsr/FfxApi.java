package com.synsenetwork.sunflower.client.fsr;

import com.synsenetwork.sunflower.client.natives.NativeLibrary;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.module.ModuleDescriptor.Version;
import java.util.StringJoiner;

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
    /**
     * One of the versions of an effect that a library holds.
     *
     * @param id   what {@link #backend} takes
     * @param name what the library calls it, such as {@code 4.0.2}
     */
    record EffectVersion(long id, String name) {
    }

    /**
     * The version of the header that the offsets of an effect are from. AMD's libraries refuse what is new in it
     * unless they are told.
     *
     * @param type of the struct that says so
     */
    record HeaderVersion(long type, int major, int minor, int patch) {
        private int packed() {
            return this.major << 22 | this.minor << 12 | this.patch;
        }
    }

    /** {@code FFX_API_RETURN_OK} */
    private static final int OK = 0;

    /** {@code ffxApiHeader}, which every struct starts with: what it is, and the next one of a chain. */
    static final long HEADER_TYPE = 0;
    static final long HEADER_NEXT = 8;

    /** {@code ffxCreateBackendVKDesc}: a header and the {@code VkDeviceContext}. */
    private static final long BACKEND_TYPE = 0x1000003;
    private static final long BACKEND_DEVICE = 16;
    private static final long BACKEND_BYTES = BACKEND_DEVICE + FfxDevice.CONTEXT_BYTES;

    /** {@code ffxQueryDescGetVersions} */
    private static final long VERSIONS_TYPE = 4;
    private static final long VERSIONS_BYTES = 56;
    private static final long VERSIONS_CREATE_TYPE = 16;
    private static final long VERSIONS_DEVICE = 24;
    private static final long VERSIONS_COUNT = 32;
    private static final long VERSIONS_IDS = 40;
    private static final long VERSIONS_NAMES = 48;
    /** More than any library has of one effect. */
    private static final int MAX_VERSIONS = 16;

    /** {@code ffxOverrideVersion} */
    private static final long OVERRIDE_TYPE = 5;
    private static final long OVERRIDE_BYTES = 24;
    private static final long OVERRIDE_VERSION_ID = 16;

    /** Of any effect: {@code ffxCreateContextDescUpscaleVersion}, {@code ffxCreateContextDescFrameGenerationVersion} */
    private static final long HEADER_VERSION_BYTES = 24;
    private static final long HEADER_VERSION = 16;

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
    /** Values of FfxApiSurfaceFormat in ffx_api_types.h. */
    static final int FORMAT_RGBA16F = 4;
    static final int FORMAT_RGBA8 = 10;
    static final int FORMAT_RG16F = 18;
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
    private final MethodHandle query;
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
        this.query = linker.downcallHandle(symbols.findOrThrow("ffxQuery"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        this.dispatch = linker.downcallHandle(symbols.findOrThrow("ffxDispatch"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    }

    /** @throws IllegalStateException if the library is missing or lacks a function */
    static FfxApi load(NativeLibrary library) {
        return library.bind(symbols -> new FfxApi(library.name(), symbols));
    }

    /**
     * Which of the library's versions of an effect is the given generation of FSR.
     *
     * @param createType that of the struct that describes a new context of the effect
     * @return the newest one of that generation
     * @throws IllegalStateException if the library has none of that generation for the device
     */
    EffectVersion selectVersion(long createType, FfxDevice device, FsrVersion version) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment count = arena.allocate(JAVA_LONG);
            MemorySegment ids = arena.allocate(JAVA_LONG, MAX_VERSIONS);
            MemorySegment names = arena.allocate(ADDRESS, MAX_VERSIONS);
            count.set(JAVA_LONG, 0, MAX_VERSIONS);

            MemorySegment deviceContext = arena.allocate(FfxDevice.CONTEXT_BYTES, ADDRESS.byteAlignment());
            device.describe(deviceContext, 0);

            MemorySegment desc = arena.allocate(VERSIONS_BYTES, ADDRESS.byteAlignment());
            desc.set(JAVA_LONG, HEADER_TYPE, VERSIONS_TYPE);
            desc.set(JAVA_LONG, VERSIONS_CREATE_TYPE, createType);
            desc.set(ADDRESS, VERSIONS_DEVICE, deviceContext);
            desc.set(ADDRESS, VERSIONS_COUNT, count);
            desc.set(ADDRESS, VERSIONS_IDS, ids);
            desc.set(ADDRESS, VERSIONS_NAMES, names);
            this.check((int) this.query.invokeExact(MemorySegment.NULL, desc), "ffxQuery");

            // The newest of the generation, as FSR 3 comes after FSR 2.
            Version newest = null;
            long newestId = 0;
            StringJoiner listed = new StringJoiner(", ", "[", "]");
            long returned = count.get(JAVA_LONG, 0);
            for (int i = 0; i < returned; i++) {
                MemorySegment pointer = names.getAtIndex(ADDRESS, i);
                if (pointer.address() == 0) {
                    throw new IllegalStateException(this.name + " returned a missing version name");
                }
                String name = pointer.reinterpret(Long.MAX_VALUE).getString(0);
                listed.add(name);
                if (!version.holds(name)) {
                    continue;
                }

                Version candidate = Version.parse(name);
                if (newest == null || candidate.compareTo(newest) > 0) {
                    newest = candidate;
                    newestId = ids.getAtIndex(JAVA_LONG, i);
                }
            }

            if (newest == null) {
                throw new IllegalStateException(this.name + " has no " + version + " for this GPU, only " + listed);
            }
            return new EffectVersion(newestId, newest.toString());
        } catch (Throwable e) {
            throw this.failure("ffxQuery", e);
        }
    }

    /**
     * The end of the chain of structs that describes a new context: what the caller knows of the effect, which version
     * of it the context is to be, and the device.
     *
     * @param versionId from {@link #selectVersion}
     */
    MemorySegment backend(Arena arena, FfxDevice device, HeaderVersion header, long versionId) {
        MemorySegment backend = arena.allocate(BACKEND_BYTES, ADDRESS.byteAlignment());
        backend.set(JAVA_LONG, HEADER_TYPE, BACKEND_TYPE);
        device.describe(backend, BACKEND_DEVICE);

        MemorySegment override = arena.allocate(OVERRIDE_BYTES, ADDRESS.byteAlignment());
        override.set(JAVA_LONG, HEADER_TYPE, OVERRIDE_TYPE);
        override.set(ADDRESS, HEADER_NEXT, backend);
        override.set(JAVA_LONG, OVERRIDE_VERSION_ID, versionId);

        MemorySegment version = arena.allocate(HEADER_VERSION_BYTES, ADDRESS.byteAlignment());
        version.set(JAVA_LONG, HEADER_TYPE, header.type);
        version.set(ADDRESS, HEADER_NEXT, override);
        version.set(JAVA_INT, HEADER_VERSION, header.packed());
        return version;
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

    /**
     * Method handles declare {@code Throwable}. Whatever goes wrong, such as a version name that doesn't parse or a
     * count past the arrays, makes the library unavailable instead of ending the game.
     */
    private IllegalStateException failure(String function, Throwable cause) {
        return cause instanceof IllegalStateException e
                ? e
                : new IllegalStateException("Calling " + this.name + "'s " + function, cause);
    }
}
