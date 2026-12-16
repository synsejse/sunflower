package com.synsenetwork.sunflower.client.nrd;

import com.synsenetwork.sunflower.Sunflower;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * The C functions of NVIDIA's Real-time Denoisers, {@code libNRD.so}, called through {@code java.lang.foreign}. The
 * library stays loaded until the game exits.
 *
 * <p>All byte offsets in this package are those of NRD 4.18 on x86-64. A minor release may change any of them, so this
 * takes no other version.
 */
public final class NrdLibrary {
    /** {@code nix/nrd.nix} builds it, {@code shell.nix} sets the variable and {@code build.gradle} the property. */
    private static final String PATH_PROPERTY = "sunflower.nrdLib";
    private static final String PATH_VARIABLE = "SUNFLOWER_NRD_LIB";

    private static final int VERSION_MAJOR = 4;
    private static final int VERSION_MINOR = 18;
    /** {@code nrd::NormalEncoding::RGBA16_SNORM}: plain normals, also from a float image. */
    private static final int NORMAL_ENCODING = 4;
    /** {@code nrd::RoughnessEncoding::LINEAR} */
    private static final int ROUGHNESS_ENCODING = 1;

    /** {@code nrd::Result::SUCCESS} */
    private static final int SUCCESS = 0;
    private static final long MAX_NAME_BYTES = 64;

    /** {@code nrd::LibraryDesc}; the four offsets of {@link BindingOffsets} come first. */
    private static final long LIBRARY_DESC_BYTES = 40;
    private static final long LIBRARY_VERSION = 28;
    private static final long LIBRARY_ENCODINGS = 31;
    /** {@code nrd::DenoiserDesc}: an identifier of our choice, which stays 0, and the denoiser. */
    private static final long DENOISER_DESC_BYTES = 8;
    /** {@code nrd::InstanceCreationDesc} */
    private static final long CREATION_DESC_BYTES = 48;
    private static final long CREATION_DENOISERS = 32;
    private static final long CREATION_DENOISER_COUNT = 40;

    /** Where NRD's SPIR-V binds the HLSL registers {@code s0}, {@code t0}, {@code b0} and {@code u0}. */
    record BindingOffsets(int samplers, int textures, int constants, int storageTextures) {
    }

    /** {@code count} structs {@code nrd::DispatchDesc}, valid until the instance's next call. */
    record Dispatches(MemorySegment array, int count) {
    }

    private final MethodHandle getLibraryDesc;
    private final MethodHandle getDenoiserString;
    private final MethodHandle createInstance;
    private final MethodHandle destroyInstance;
    private final MethodHandle getInstanceDesc;
    private final MethodHandle setCommonSettings;
    private final MethodHandle setDenoiserSettings;
    private final MethodHandle getComputeDispatches;
    final BindingOffsets bindingOffsets;

    private NrdLibrary(SymbolLookup symbols) {
        // C++ references are pointers, and every enum is a uint32_t.
        this.getLibraryDesc = this.bind(symbols, "GetLibraryDesc", ADDRESS);
        this.getDenoiserString = this.bind(symbols, "GetDenoiserString", ADDRESS, JAVA_INT);
        this.createInstance = this.bind(symbols, "CreateInstance", JAVA_INT, ADDRESS, ADDRESS);
        this.destroyInstance = Linker.nativeLinker().downcallHandle(
                symbols.findOrThrow("DestroyInstance"), FunctionDescriptor.ofVoid(ADDRESS));
        this.getInstanceDesc = this.bind(symbols, "GetInstanceDesc", ADDRESS, ADDRESS);
        this.setCommonSettings = this.bind(symbols, "SetCommonSettings", JAVA_INT, ADDRESS, ADDRESS);
        this.setDenoiserSettings = this.bind(symbols, "SetDenoiserSettings", JAVA_INT, ADDRESS, JAVA_INT, ADDRESS);
        this.getComputeDispatches = this.bind(symbols, "GetComputeDispatches",
                JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS);
        this.bindingOffsets = this.checkLibrary();
    }

    /** @throws IllegalStateException if the library is missing, or not the build that this package describes */
    public static NrdLibrary load() {
        String path = System.getProperty(PATH_PROPERTY, System.getenv(PATH_VARIABLE));
        if (path == null) {
            throw new IllegalStateException(
                    "Neither -D" + PATH_PROPERTY + " nor " + PATH_VARIABLE + " says where NRD is");
        }

        try {
            return new NrdLibrary(SymbolLookup.libraryLookup(Path.of(path), Arena.global()));
        } catch (RuntimeException e) {
            throw new IllegalStateException("Can't use NRD from " + path, e);
        }
    }

    /** @return an instance with a single denoiser, whose identifier is 0 */
    MemorySegment createInstance(NrdMethod method) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment denoiser = arena.allocate(DENOISER_DESC_BYTES, Integer.BYTES);
            denoiser.set(JAVA_INT, Integer.BYTES, method.value);

            // The allocation callbacks stay null, which makes NRD use its own.
            MemorySegment desc = arena.allocate(CREATION_DESC_BYTES, ADDRESS.byteAlignment());
            desc.set(ADDRESS, CREATION_DENOISERS, denoiser);
            desc.set(JAVA_INT, CREATION_DENOISER_COUNT, 1);

            MemorySegment pInstance = arena.allocate(ADDRESS);
            this.check((int) this.createInstance.invokeExact(desc, pInstance), "CreateInstance");
            return pInstance.get(ADDRESS, 0);
        } catch (Throwable e) {
            throw this.failure("CreateInstance", e);
        }
    }

    void destroyInstance(MemorySegment instance) {
        try {
            this.destroyInstance.invokeExact(instance);
        } catch (Throwable e) {
            throw this.failure("DestroyInstance", e);
        }
    }

    /** The instance's {@code nrd::InstanceDesc}, which never changes. */
    MemorySegment instanceDesc(MemorySegment instance, long sizeBytes) {
        try {
            return ((MemorySegment) this.getInstanceDesc.invokeExact(instance)).reinterpret(sizeBytes);
        } catch (Throwable e) {
            throw this.failure("GetInstanceDesc", e);
        }
    }

    /**
     * What to run this frame. NRD copies both settings.
     *
     * @param common    {@code nrd::CommonSettings}
     * @param settings  the struct that {@code NRDSettings.h} pairs with the instance's denoiser
     * @param descBytes the size of {@code nrd::DispatchDesc}
     */
    Dispatches dispatches(MemorySegment instance, MemorySegment common, MemorySegment settings, long descBytes) {
        try (Arena arena = Arena.ofConfined()) {
            this.check((int) this.setCommonSettings.invokeExact(instance, common), "SetCommonSettings");
            this.check((int) this.setDenoiserSettings.invokeExact(instance, 0, settings), "SetDenoiserSettings");

            MemorySegment identifier = arena.allocate(JAVA_INT);
            MemorySegment pDispatches = arena.allocate(ADDRESS);
            MemorySegment pCount = arena.allocate(JAVA_INT);
            this.check((int) this.getComputeDispatches.invokeExact(instance, identifier, 1, pDispatches, pCount),
                    "GetComputeDispatches");

            int count = pCount.get(JAVA_INT, 0);
            return new Dispatches(pDispatches.get(ADDRESS, 0).reinterpret(count * descBytes), count);
        } catch (Throwable e) {
            throw this.failure("GetComputeDispatches", e);
        }
    }

    /** Guards the hardcoded offsets, enum values and G-buffer encodings against any other build of NRD. */
    private BindingOffsets checkLibrary() {
        MemorySegment desc;
        try {
            desc = ((MemorySegment) this.getLibraryDesc.invokeExact()).reinterpret(LIBRARY_DESC_BYTES);
            for (NrdMethod method : NrdMethod.values()) {
                String name = ((MemorySegment) this.getDenoiserString.invokeExact(method.value))
                        .reinterpret(MAX_NAME_BYTES).getString(0);
                if (!method.name().equals(name)) {
                    throw new IllegalStateException("NRD calls " + method + " " + name);
                }
            }
        } catch (Throwable e) {
            throw this.failure("GetLibraryDesc", e);
        }

        int major = desc.get(JAVA_BYTE, LIBRARY_VERSION);
        int minor = desc.get(JAVA_BYTE, LIBRARY_VERSION + 1);
        int build = desc.get(JAVA_BYTE, LIBRARY_VERSION + 2);
        if (major != VERSION_MAJOR || minor != VERSION_MINOR) {
            throw new IllegalStateException("Expected NRD %d.%d, found %d.%d.%d".formatted(
                    VERSION_MAJOR, VERSION_MINOR, major, minor, build));
        }

        int normals = desc.get(JAVA_BYTE, LIBRARY_ENCODINGS);
        int roughness = desc.get(JAVA_BYTE, LIBRARY_ENCODINGS + 1);
        if (normals != NORMAL_ENCODING || roughness != ROUGHNESS_ENCODING) {
            throw new IllegalStateException("NRD was built for normal encoding %d and roughness encoding %d"
                    .formatted(normals, roughness));
        }

        Sunflower.LOGGER.info("Loaded NRD {}.{}.{}", major, minor, build);
        return new BindingOffsets(desc.get(JAVA_INT, 0), desc.get(JAVA_INT, 4), desc.get(JAVA_INT, 8),
                desc.get(JAVA_INT, 12));
    }

    private MethodHandle bind(SymbolLookup symbols, String function, ValueLayout result, MemoryLayout... arguments) {
        return Linker.nativeLinker().downcallHandle(
                symbols.findOrThrow(function), FunctionDescriptor.of(result, arguments));
    }

    private void check(int result, String function) {
        if (result != SUCCESS) {
            throw new IllegalStateException("NRD's " + function + " returned " + result);
        }
    }

    /** Method handles declare {@code Throwable}, though only our own checks and the JVM itself throw here. */
    private RuntimeException failure(String function, Throwable cause) {
        return cause instanceof RuntimeException e ? e : new IllegalStateException("Calling NRD's " + function, cause);
    }
}
