package com.synsenetwork.sunflower.client.dlss;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.natives.NativeLibrary;
import org.lwjgl.system.Platform;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The Vulkan functions of NVIDIA's NGX SDK, called through {@code java.lang.foreign}. NVIDIA ships the SDK as a static
 * library; {@code nix/linux/ngx.nix} and {@code nix/windows/ngx.nix} link it into a shared one without code of ours.
 * The SDK finds the NGX core of the driver and loads the feature libraries ({@code libnvidia-ngx-dlss.so.*},
 * {@code nvngx_dlss.dll} and the same for DLSS-D and DLSS-G) from the folder that this library is in. It stays loaded
 * until the game exits.
 *
 * <p>All byte offsets and constants are those of the DLSS SDK v310.9.16 headers ({@code nvsdk_ngx_defs.h},
 * {@code nvsdk_ngx_defs_vk.h}, {@code nvsdk_ngx_vk.h}), checked with clang 21 for both {@code x86_64-linux-gnu} and
 * {@code x86_64-pc-windows-msvc}: they are the same on both, but {@code wchar_t} is 4 bytes on Linux and 2 on Windows.
 */
public final class NgxLibrary {
    /** {@code nix/linux/ngx.nix} builds the one for Linux, {@code nix/windows/ngx.nix} the one for Windows. */
    static final NativeLibrary LIBRARY = new NativeLibrary("NGX", "libnvsdk_ngx.so", "nvsdk_ngx.dll");

    /** {@code NVSDK_NGX_Version_API}: the SDK version that the structs are of. */
    static final int SDK_VERSION = 0x15;
    /** {@code NVSDK_NGX_Result_Success}. Failures all have {@link #FAILURE_MASK} set to {@link #FAILURE}. */
    static final int SUCCESS = 1;
    private static final int FAILURE = 0xBAD00000;
    private static final int FAILURE_MASK = 0xFFF00000;
    /** {@code NVSDK_NGX_Result_FAIL_FeatureNotSupported} */
    private static final int FEATURE_NOT_SUPPORTED = FAILURE | 1;
    /** {@code NVSDK_NGX_ENGINE_TYPE_CUSTOM} */
    private static final int ENGINE_CUSTOM = 0;
    /** {@code NVSDK_NGX_Application_Identifier_Type_Project_Id} */
    private static final int IDENTIFIER_PROJECT_ID = 1;
    /** {@code NVSDK_NGX_LOGGING_LEVEL_ON}: what NGX logs anyway, without its verbose part. */
    private static final int LOGGING_ON = 1;

    /** {@code NVSDK_NGX_FeatureCommonInfo}, with its {@code PathListInfo} and {@code LoggingInfo} inline. */
    private static final long COMMON_INFO_BYTES = 40;
    private static final long COMMON_INFO_PATHS = 0;
    private static final long COMMON_INFO_PATH_COUNT = 8;
    private static final long COMMON_INFO_LOG_CALLBACK = 24;
    private static final long COMMON_INFO_LOG_LEVEL = 32;

    /** {@code NVSDK_NGX_FeatureDiscoveryInfo}, with its {@code NVSDK_NGX_ProjectIdDescription} inline. */
    private static final long DISCOVERY_BYTES = 56;
    private static final long DISCOVERY_SDK_VERSION = 0;
    private static final long DISCOVERY_FEATURE = 4;
    private static final long DISCOVERY_IDENTIFIER_TYPE = 8;
    private static final long DISCOVERY_PROJECT_ID = 16;
    private static final long DISCOVERY_ENGINE_TYPE = 24;
    private static final long DISCOVERY_ENGINE_VERSION = 32;
    private static final long DISCOVERY_DATA_PATH = 40;
    private static final long DISCOVERY_COMMON_INFO = 48;

    /** {@code NVSDK_NGX_FeatureRequirement} */
    private static final long REQUIREMENT_BYTES = 264;
    private static final long REQUIREMENT_SUPPORTED = 0;
    private static final long REQUIREMENT_MIN_ARCHITECTURE = 4;
    private static final long REQUIREMENT_MIN_OS = 8;
    /** {@code NVSDK_NGX_Feature_Support_Result} bits. */
    private static final int UNSUPPORTED_DRIVER = 2;
    private static final int UNSUPPORTED_ADAPTER = 4;
    private static final int UNSUPPORTED_OS = 8;
    private static final int UNSUPPORTED_NOT_IMPLEMENTED = 16;

    /** {@code VkExtensionProperties}: the name, then its version. */
    private static final long EXTENSION_PROPERTIES_BYTES = 260;

    /** {@code NVSDK_NGX_Resource_VK}, with its {@code NVSDK_NGX_ImageViewInfo_VK} and its range inline. */
    private static final long RESOURCE_BYTES = 56;
    private static final long RESOURCE_VIEW = 0;
    private static final long RESOURCE_IMAGE = 8;
    private static final long RESOURCE_ASPECT_MASK = 16;
    private static final long RESOURCE_LEVEL_COUNT = 24;
    private static final long RESOURCE_LAYER_COUNT = 32;
    private static final long RESOURCE_FORMAT = 36;
    private static final long RESOURCE_WIDTH = 40;
    private static final long RESOURCE_HEIGHT = 44;
    /** {@code Type} stays 0, {@code NVSDK_NGX_RESOURCE_VK_TYPE_VK_IMAGEVIEW}. */
    private static final long RESOURCE_READ_WRITE = 52;
    /** {@code VK_IMAGE_ASPECT_COLOR_BIT} */
    private static final int ASPECT_COLOR = 1;

    /** What one feature can't do without, as the driver reports it before NGX is initialised. */
    record Requirement(boolean supported, String reason) {
    }

    private final Path folder;
    private final Charset wideCharset;
    private final int wideCharBytes;
    private final MethodHandle initWithProjectId;
    private final MethodHandle shutdown;
    private final MethodHandle getCapabilityParameters;
    private final MethodHandle destroyParameters;
    private final MethodHandle getFeatureRequirements;
    private final MethodHandle getDeviceExtensionRequirements;
    private final MethodHandle createFeature;
    private final MethodHandle evaluateFeature;
    private final MethodHandle releaseFeature;
    final MethodHandle setInt;
    final MethodHandle setUnsigned;
    final MethodHandle setFloat;
    final MethodHandle setUnsignedLong;
    final MethodHandle setPointer;
    final MethodHandle getInt;
    final MethodHandle getUnsigned;
    final MethodHandle getFloat;
    final MethodHandle getPointer;

    private NgxLibrary(Path folder, SymbolLookup symbols) {
        this.folder = folder;
        if (Platform.get() == Platform.WINDOWS) {
            this.wideCharset = StandardCharsets.UTF_16LE;
            this.wideCharBytes = 2;
        } else {
            this.wideCharset = Charset.forName("UTF-32LE");
            this.wideCharBytes = 4;
        }

        this.initWithProjectId = this.bind(symbols, "NVSDK_NGX_VULKAN_Init_with_ProjectID", ADDRESS, JAVA_INT, ADDRESS,
                ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT);
        this.shutdown = this.bind(symbols, "NVSDK_NGX_VULKAN_Shutdown1", ADDRESS);
        this.getCapabilityParameters = this.bind(symbols, "NVSDK_NGX_VULKAN_GetCapabilityParameters", ADDRESS);
        this.destroyParameters = this.bind(symbols, "NVSDK_NGX_VULKAN_DestroyParameters", ADDRESS);
        this.getFeatureRequirements = this.bind(symbols, "NVSDK_NGX_VULKAN_GetFeatureRequirements",
                ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        this.getDeviceExtensionRequirements = this.bind(symbols,
                "NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements", ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        this.createFeature = this.bind(symbols, "NVSDK_NGX_VULKAN_CreateFeature1",
                ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS);
        this.evaluateFeature = this.bind(symbols, "NVSDK_NGX_VULKAN_EvaluateFeature_C",
                ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        this.releaseFeature = this.bind(symbols, "NVSDK_NGX_VULKAN_ReleaseFeature", ADDRESS);

        // The parameter maps are C++ objects; these C functions of the SDK call into them.
        Linker linker = Linker.nativeLinker();
        this.setInt = linker.downcallHandle(symbols.findOrThrow("NVSDK_NGX_Parameter_SetI"),
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT));
        this.setUnsigned = linker.downcallHandle(symbols.findOrThrow("NVSDK_NGX_Parameter_SetUI"),
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT));
        this.setFloat = linker.downcallHandle(symbols.findOrThrow("NVSDK_NGX_Parameter_SetF"),
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_FLOAT));
        this.setUnsignedLong = linker.downcallHandle(symbols.findOrThrow("NVSDK_NGX_Parameter_SetULL"),
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_LONG));
        this.setPointer = linker.downcallHandle(symbols.findOrThrow("NVSDK_NGX_Parameter_SetVoidPointer"),
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS));
        this.getInt = this.bind(symbols, "NVSDK_NGX_Parameter_GetI", ADDRESS, ADDRESS, ADDRESS);
        this.getUnsigned = this.bind(symbols, "NVSDK_NGX_Parameter_GetUI", ADDRESS, ADDRESS, ADDRESS);
        this.getFloat = this.bind(symbols, "NVSDK_NGX_Parameter_GetF", ADDRESS, ADDRESS, ADDRESS);
        this.getPointer = this.bind(symbols, "NVSDK_NGX_Parameter_GetVoidPointer", ADDRESS, ADDRESS, ADDRESS);
    }

    /** @throws IllegalStateException if the library is missing, lacks a function, or is where NGX can't load from */
    static NgxLibrary load() {
        Path folder = LIBRARY.path().toAbsolutePath().getParent();
        // It then looks for its features nowhere and says that they aren't implemented.
        if (Platform.get() == Platform.LINUX && !StandardCharsets.US_ASCII.newEncoder().canEncode(folder.toString())) {
            throw new IllegalStateException(
                    "NGX for Linux only loads from paths in ASCII, which this isn't: " + folder);
        }
        return LIBRARY.bind(symbols -> new NgxLibrary(folder, symbols));
    }

    /** Where the feature libraries are looked for: next to this one. */
    Path folder() {
        return this.folder;
    }

    static boolean failed(int result) {
        return (result & FAILURE_MASK) == FAILURE;
    }

    /** {@code NVSDK_NGX_Result} as its name in the headers, for messages. */
    static String describe(int result) {
        if (result == SUCCESS) {
            return "Success";
        }

        String name = switch (result & ~FAILURE_MASK) {
            case 1 -> "FeatureNotSupported";
            case 2 -> "PlatformError";
            case 3 -> "FeatureAlreadyExists";
            case 4 -> "FeatureNotFound";
            case 5 -> "InvalidParameter";
            case 6 -> "ScratchBufferTooSmall";
            case 7 -> "NotInitialized";
            case 8 -> "UnsupportedInputFormat";
            case 9 -> "RWFlagMissing";
            case 10 -> "MissingInput";
            case 11 -> "UnableToInitializeFeature";
            case 12 -> "OutOfDate";
            case 13 -> "OutOfGPUMemory";
            case 14 -> "UnsupportedFormat";
            case 15 -> "UnableToWriteToAppDataPath";
            case 16 -> "UnsupportedParameter";
            case 17 -> "Denied";
            case 18 -> "NotImplemented";
            default -> "Fail";
        };
        return name + " (0x" + Integer.toHexString(result) + ")";
    }

    /** A {@code wchar_t} string, as NGX takes paths. */
    MemorySegment wideString(Arena arena, String text) {
        byte[] bytes = text.getBytes(this.wideCharset);
        MemorySegment string = arena.allocate(bytes.length + this.wideCharBytes, this.wideCharBytes);
        MemorySegment.copy(bytes, 0, string, JAVA_BYTE, 0, bytes.length);
        return string;
    }

    /**
     * {@code NVSDK_NGX_FeatureCommonInfo}: the folder of the feature libraries, and where NGX logs to besides its file.
     *
     * @param logCallback {@code void(const char *message, NVSDK_NGX_Logging_Level, NVSDK_NGX_Feature)}, called from
     *                    any thread
     */
    MemorySegment commonInfo(Arena arena, MemorySegment logCallback) {
        MemorySegment paths = arena.allocate(ADDRESS);
        paths.set(ADDRESS, 0, this.wideString(arena, this.folder.toString()));

        MemorySegment info = arena.allocate(COMMON_INFO_BYTES, ADDRESS.byteAlignment());
        info.set(ADDRESS, COMMON_INFO_PATHS, paths);
        info.set(JAVA_INT, COMMON_INFO_PATH_COUNT, 1);
        info.set(ADDRESS, COMMON_INFO_LOG_CALLBACK, logCallback);
        info.set(JAVA_INT, COMMON_INFO_LOG_LEVEL, LOGGING_ON);
        return info;
    }

    /** {@code NVSDK_NGX_FeatureDiscoveryInfo}: what {@link #init} is going to get, for questions before it. */
    MemorySegment discoveryInfo(Arena arena, int feature, String projectId, String engineVersion, String dataPath,
                                MemorySegment commonInfo) {
        MemorySegment info = arena.allocate(DISCOVERY_BYTES, ADDRESS.byteAlignment());
        info.set(JAVA_INT, DISCOVERY_SDK_VERSION, SDK_VERSION);
        info.set(JAVA_INT, DISCOVERY_FEATURE, feature);
        info.set(JAVA_INT, DISCOVERY_IDENTIFIER_TYPE, IDENTIFIER_PROJECT_ID);
        info.set(ADDRESS, DISCOVERY_PROJECT_ID, arena.allocateFrom(projectId));
        info.set(JAVA_INT, DISCOVERY_ENGINE_TYPE, ENGINE_CUSTOM);
        info.set(ADDRESS, DISCOVERY_ENGINE_VERSION, arena.allocateFrom(engineVersion));
        info.set(ADDRESS, DISCOVERY_DATA_PATH, this.wideString(arena, dataPath));
        info.set(ADDRESS, DISCOVERY_COMMON_INFO, commonInfo);
        return info;
    }

    /** Whether the GPU, the driver and the system can run a feature at all. Works before {@link #init}. */
    Requirement requirement(long instance, long physicalDevice, MemorySegment discoveryInfo) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment requirement = arena.allocate(REQUIREMENT_BYTES, Integer.BYTES);
            int result = (int) this.getFeatureRequirements.invokeExact(MemorySegment.ofAddress(instance),
                    MemorySegment.ofAddress(physicalDevice), discoveryInfo, requirement);
            if (failed(result)) {
                return new Requirement(false, "driver requirement query failed: " + describe(result));
            }

            int unsupported = requirement.get(JAVA_INT, REQUIREMENT_SUPPORTED);
            if (unsupported == 0) {
                return new Requirement(true, "");
            }

            List<String> reasons = new ArrayList<>();
            if ((unsupported & UNSUPPORTED_DRIVER) != 0) {
                reasons.add("driver too old");
            }
            if ((unsupported & UNSUPPORTED_ADAPTER) != 0) {
                reasons.add("requires GPU architecture 0x"
                        + Integer.toHexString(requirement.get(JAVA_INT, REQUIREMENT_MIN_ARCHITECTURE)) + " or newer");
            }
            if ((unsupported & UNSUPPORTED_OS) != 0) {
                reasons.add("requires OS " + requirement.getString(REQUIREMENT_MIN_OS) + " or newer");
            }
            if ((unsupported & UNSUPPORTED_NOT_IMPLEMENTED) != 0) {
                reasons.add("not implemented by this driver");
            }
            if (reasons.isEmpty()) {
                reasons.add("driver requirement unknown (0x" + Integer.toHexString(unsupported) + ")");
            }
            return new Requirement(false, String.join(", ", reasons));
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_GetFeatureRequirements", e);
        }
    }

    /** The device extensions that NGX wants for a feature. Works before {@link #init}. */
    List<String> deviceExtensions(long instance, long physicalDevice, MemorySegment discoveryInfo) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment count = arena.allocate(JAVA_INT);
            MemorySegment pProperties = arena.allocate(ADDRESS);
            this.check((int) this.getDeviceExtensionRequirements.invokeExact(MemorySegment.ofAddress(instance),
                    MemorySegment.ofAddress(physicalDevice), discoveryInfo, count, pProperties),
                    "NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements");

            // NGX keeps the array.
            int extensionCount = count.get(JAVA_INT, 0);
            MemorySegment properties = pProperties.get(ADDRESS, 0)
                    .reinterpret(extensionCount * EXTENSION_PROPERTIES_BYTES);
            List<String> names = new ArrayList<>(extensionCount);
            for (int i = 0; i < extensionCount; i++) {
                names.add(properties.getString(i * EXTENSION_PROPERTIES_BYTES));
            }
            return names;
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements", e);
        }
    }

    /**
     * Readies NGX for the game's device. Once per device, before anything but {@link #requirement} and
     * {@link #deviceExtensions}.
     *
     * @param dataPath a folder that NGX can write its logs to, which has to exist
     * @throws IllegalStateException with what NGX returned, if the GPU, driver or system can't run it
     */
    void init(String projectId, String engineVersion, String dataPath, long instance, long physicalDevice,
              long device, long getInstanceProcAddr, long getDeviceProcAddr, MemorySegment commonInfo) {
        try (Arena arena = Arena.ofConfined()) {
            int result = (int) this.initWithProjectId.invokeExact(arena.allocateFrom(projectId), ENGINE_CUSTOM,
                    arena.allocateFrom(engineVersion), this.wideString(arena, dataPath),
                    MemorySegment.ofAddress(instance), MemorySegment.ofAddress(physicalDevice),
                    MemorySegment.ofAddress(device), MemorySegment.ofAddress(getInstanceProcAddr),
                    MemorySegment.ofAddress(getDeviceProcAddr), commonInfo, SDK_VERSION);
            if (result == FEATURE_NOT_SUPPORTED && Platform.get() == Platform.LINUX) {
                // It says so of any GPU when it can't load what the driver brings.
                throw new IllegalStateException("the GPU can't run it, or the driver's libnvidia-ngx.so.1 or "
                        + "libnvidia-ml.so.1 isn't where libraries are looked for (LD_LIBRARY_PATH)");
            }
            this.check(result, "NVSDK_NGX_VULKAN_Init_with_ProjectID");
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_Init_with_ProjectID", e);
        }
    }

    /** Releases what NGX keeps for the device. Every feature has to be released before. */
    void shutdown(long device) {
        try {
            this.check((int) this.shutdown.invokeExact(MemorySegment.ofAddress(device)), "NVSDK_NGX_VULKAN_Shutdown1");
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_Shutdown1", e);
        }
    }

    /**
     * A parameter map that NGX has filled with what the device can do, which the features also take their settings
     * from. Only after {@link #init}.
     */
    NgxParameters capabilityParameters() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pParameters = arena.allocate(ADDRESS);
            this.check((int) this.getCapabilityParameters.invokeExact(pParameters),
                    "NVSDK_NGX_VULKAN_GetCapabilityParameters");
            return new NgxParameters(this, pParameters.get(ADDRESS, 0));
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_GetCapabilityParameters", e);
        }
    }

    void destroyParameters(MemorySegment parameters) {
        try {
            this.check((int) this.destroyParameters.invokeExact(parameters), "NVSDK_NGX_VULKAN_DestroyParameters");
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_DestroyParameters", e);
        }
    }

    /**
     * Creates a feature from the settings in the map. It may record commands that have to run before its first
     * evaluation.
     *
     * @return the {@code NVSDK_NGX_Handle *} of the feature
     * @throws IllegalStateException with what NGX returned
     */
    MemorySegment createFeature(long device, long commandBuffer, int feature, NgxParameters parameters) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pHandle = arena.allocate(ADDRESS);
            this.check((int) this.createFeature.invokeExact(MemorySegment.ofAddress(device),
                    MemorySegment.ofAddress(commandBuffer), feature, parameters.segment, pHandle),
                    "NVSDK_NGX_VULKAN_CreateFeature1");
            return pHandle.get(ADDRESS, 0);
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_CreateFeature1", e);
        }
    }

    /** Records the work of a feature with the inputs in the map. NGX binds pipelines and descriptors of its own. */
    void evaluateFeature(long commandBuffer, MemorySegment handle, NgxParameters parameters) {
        try {
            this.check((int) this.evaluateFeature.invokeExact(MemorySegment.ofAddress(commandBuffer), handle,
                    parameters.segment, MemorySegment.NULL), "NVSDK_NGX_VULKAN_EvaluateFeature_C");
        } catch (Throwable e) {
            throw failure("NVSDK_NGX_VULKAN_EvaluateFeature_C", e);
        }
    }

    /**
     * Doesn't wait for the GPU, so everything recorded with the feature has to be finished. A failure is only logged,
     * as what frees things between two frames can't do anything about it.
     */
    void releaseFeature(MemorySegment handle) {
        try {
            this.check((int) this.releaseFeature.invokeExact(handle), "NVSDK_NGX_VULKAN_ReleaseFeature");
        } catch (Throwable e) {
            Sunflower.LOGGER.warn("Releasing a feature of NGX failed", e);
        }
    }

    /**
     * {@code NVSDK_NGX_Resource_VK} for the whole of a 2D colour image with one level and layer. NGX expects images
     * that it reads to be sampled ones and those it writes to be storage images.
     *
     * @param writes whether NGX writes to it, which needs {@code VK_IMAGE_USAGE_STORAGE_BIT}
     */
    MemorySegment imageResource(Arena arena, long view, long image, int format, int width, int height,
                                boolean writes) {
        MemorySegment resource = arena.allocate(RESOURCE_BYTES, ADDRESS.byteAlignment());
        resource.set(JAVA_LONG, RESOURCE_VIEW, view);
        resource.set(JAVA_LONG, RESOURCE_IMAGE, image);
        resource.set(JAVA_INT, RESOURCE_ASPECT_MASK, ASPECT_COLOR);
        resource.set(JAVA_INT, RESOURCE_LEVEL_COUNT, 1);
        resource.set(JAVA_INT, RESOURCE_LAYER_COUNT, 1);
        resource.set(JAVA_INT, RESOURCE_FORMAT, format);
        resource.set(JAVA_INT, RESOURCE_WIDTH, width);
        resource.set(JAVA_INT, RESOURCE_HEIGHT, height);
        resource.set(JAVA_BOOLEAN, RESOURCE_READ_WRITE, writes);
        return resource;
    }

    private void check(int result, String function) {
        if (failed(result)) {
            throw new IllegalStateException(function + " returned " + describe(result));
        }
    }

    /** Every function of the SDK but the parameter setters returns an {@code NVSDK_NGX_Result}. */
    private MethodHandle bind(SymbolLookup symbols, String name, MemoryLayout... arguments) {
        return Linker.nativeLinker().downcallHandle(symbols.findOrThrow(name),
                FunctionDescriptor.of(JAVA_INT, arguments));
    }

    /** Method handles declare {@code Throwable}, though only our own checks and the JVM itself throw here. */
    static RuntimeException failure(String function, Throwable cause) {
        return cause instanceof RuntimeException e
                ? e
                : new IllegalStateException("Calling NGX's " + function, cause);
    }
}
