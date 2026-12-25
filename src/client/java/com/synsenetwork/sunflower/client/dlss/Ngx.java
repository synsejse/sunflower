package com.synsenetwork.sunflower.client.dlss;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.NVXBinaryImport;
import org.lwjgl.vulkan.NVXImageViewHandle;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VKCapabilitiesDevice;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * NVIDIA's NGX on the game's device, which DLSS, Ray Reconstruction and frame generation share. It is readied when a
 * feature is first asked for, and only on NVIDIA GPUs, so that it costs nothing elsewhere. Its log goes to the game's
 * log and to {@code sunflower/ngx} in the game's folder. Render thread only, as NGX isn't thread-safe.
 */
public final class Ngx implements AutoCloseable {
    private static final int NVIDIA_VENDOR_ID = 0x10DE;
    /** NGX wants a GUID-like id from engines that have none from NVIDIA. This one is Sunflower's own. */
    private static final String PROJECT_ID = "5c1f3a8e-2d47-4b9a-9e61-7a0d3c5b8f24";
    private static final String ENGINE_VERSION = "1.0";
    private static final String DATA_FOLDER = "sunflower/ngx";
    /** Written next to the library by {@code nix/natives.nix}. */
    private static final String SDK_VERSION_FILE = "dlss-sdk-version";
    private static final String UNKNOWN_SDK_VERSION = "Unknown";
    /**
     * What NGX calls errors while all is well: it looks for a file with settings, and for a program that updates it,
     * over and over.
     */
    private static final List<String> USUAL_ERRORS = List.of("Invalid configuration file", "nvidia-ngx-updater");
    /** {@code NVSDK_NGX_LOGGING_LEVEL_VERBOSE} */
    private static final int LOG_LEVEL_VERBOSE = 2;

    private final SunflowerVulkanContext ctx;
    private @Nullable NgxLibrary library;
    /** {@code NVSDK_NGX_FeatureCommonInfo}, which stays valid as long as NGX may log. */
    private @Nullable MemorySegment commonInfo;
    private @Nullable String dataPath;
    /** Why NGX can't run at all, once that is known. */
    private @Nullable IllegalStateException unusable;
    private @Nullable NgxParameters capabilities;
    private boolean closed;

    public Ngx(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    /**
     * The version of the SDK that {@code nix/natives.nix} has packed, which is known even where the driver can't load
     * NGX. A folder of libraries from elsewhere may come without it.
     */
    public String sdkVersion() {
        Path file = NgxLibrary.LIBRARY.folder().resolve(SDK_VERSION_FILE);
        if (!Files.isRegularFile(file)) {
            return UNKNOWN_SDK_VERSION;
        }

        try {
            return Files.readString(file).strip();
        } catch (IOException e) {
            return UNKNOWN_SDK_VERSION;
        }
    }

    /**
     * NGX, ready for a feature.
     *
     * @throws IllegalStateException with the reason if the GPU, the driver, the system or the files can't run it
     */
    public NgxLibrary require(NgxFeature feature) {
        NgxLibrary ready = this.initialized();
        VkDevice device = this.ctx.vkDevice();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment discovery = ready.discoveryInfo(arena, feature.id, PROJECT_ID, ENGINE_VERSION,
                    this.dataPath, this.commonInfo);
            long instance = device.getPhysicalDevice().getInstance().address();
            long physicalDevice = device.getPhysicalDevice().address();

            NgxLibrary.Requirement requirement = ready.requirement(instance, physicalDevice, discovery);
            if (!requirement.supported()) {
                throw new IllegalStateException(requirement.reason());
            }

            // Ours are enabled by RayTracingFeatures.DLSS; anything more is NGX's news and only worth a line.
            List<String> missing = ready.deviceExtensions(instance, physicalDevice, discovery).stream()
                    .filter(name -> !this.deviceHas(name))
                    .toList();
            if (!missing.isEmpty()) {
                Sunflower.LOGGER.warn("NGX wants {} for {}, which the device was created without", missing,
                        feature.title);
            }
        }

        this.checkAvailable(feature);
        return ready;
    }

    /** The map that NGX fills with what the device can do. Only after {@link #require}. */
    public NgxParameters capabilities() {
        return this.capabilities;
    }

    /** Loads and initialises NGX once. */
    private NgxLibrary initialized() {
        if (this.unusable != null) {
            throw this.unusable;
        }
        if (this.library != null) {
            return this.library;
        }

        try {
            this.library = this.initialize();
            return this.library;
        } catch (IllegalStateException e) {
            this.unusable = e;
            throw e;
        }
    }

    private NgxLibrary initialize() {
        VkDevice device = this.ctx.vkDevice();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
            VK12.vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), properties);
            if (properties.vendorID() != NVIDIA_VENDOR_ID) {
                throw new IllegalStateException(
                        "requires an NVIDIA GPU, and the game runs on " + properties.deviceNameString());
            }
        }

        VKCapabilitiesDevice capabilities = device.getCapabilities();
        if (!capabilities.VK_NVX_binary_import || !capabilities.VK_NVX_image_view_handle) {
            throw new IllegalStateException("driver lacks "
                    + NVXBinaryImport.VK_NVX_BINARY_IMPORT_EXTENSION_NAME + " or "
                    + NVXImageViewHandle.VK_NVX_IMAGE_VIEW_HANDLE_EXTENSION_NAME);
        }

        NgxLibrary loaded = NgxLibrary.load();
        Path data = FabricLoader.getInstance().getGameDir().resolve(DATA_FOLDER).toAbsolutePath();
        try {
            Files.createDirectories(data);
        } catch (IOException e) {
            throw new IllegalStateException("cannot create NGX log folder " + data, e);
        }

        // The upcall lives as long as the game, as NGX may log from its own threads until it is shut down.
        Arena forever = Arena.global();
        MemorySegment logCallback;
        try {
            MethodHandle log = MethodHandles.lookup().findVirtual(Ngx.class, "log",
                    MethodType.methodType(void.class, MemorySegment.class, int.class, int.class)).bindTo(this);
            logCallback = Linker.nativeLinker().upcallStub(log,
                    FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, JAVA_INT), forever);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot create NGX log callback", e);
        }

        this.dataPath = data.toString();
        this.commonInfo = loaded.commonInfo(forever, logCallback);
        long getInstanceProcAddr = VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
        loaded.init(PROJECT_ID, ENGINE_VERSION, this.dataPath, device.getPhysicalDevice().getInstance().address(),
                device.getPhysicalDevice().address(), device.address(), getInstanceProcAddr,
                capabilities.vkGetDeviceProcAddr, this.commonInfo);
        try {
            this.capabilities = loaded.capabilityParameters();
        } catch (IllegalStateException e) {
            this.shutdown(loaded);
            throw e;
        }

        Sunflower.LOGGER.info("NGX is ready, loading features from {} and logging to {}", loaded.folder(), data);
        return loaded;
    }

    /** What the driver says about a feature after NGX is initialised: whether it's there, and else why not. */
    private void checkAvailable(NgxFeature feature) {
        if (this.capabilities.getInt(feature.prefix + ".Available").orElse(0) != 0) {
            return;
        }

        if (this.capabilities.getInt(feature.prefix + ".NeedsUpdatedDriver").orElse(0) != 0) {
            int major = this.capabilities.getUnsigned(feature.prefix + ".MinDriverVersionMajor").orElse(0);
            int minor = this.capabilities.getUnsigned(feature.prefix + ".MinDriverVersionMinor").orElse(0);
            throw new IllegalStateException("requires driver " + major + "." + minor + " or newer");
        }

        OptionalInt initResult = this.capabilities.getInt(feature.prefix + ".FeatureInitResult");
        if (initResult.isPresent() && NgxLibrary.failed(initResult.getAsInt())) {
            throw new IllegalStateException("driver failed to load it from " + this.library.folder() + ": "
                    + NgxLibrary.describe(initResult.getAsInt()));
        }
        throw new IllegalStateException("driver reports it unavailable, library folder " + this.library.folder());
    }

    /** Whether the device was created with an extension, by the flag that LWJGL keeps under its name. */
    private boolean deviceHas(String extension) {
        VKCapabilitiesDevice capabilities = this.ctx.vkDevice().getCapabilities();
        try {
            return VKCapabilitiesDevice.class.getField(extension).getBoolean(capabilities);
        } catch (ReflectiveOperationException e) {
            // LWJGL doesn't know it, so neither vanilla nor we can have enabled it.
            return false;
        }
    }

    /** Called by NGX from any of its threads. Nothing may be thrown back into it. */
    private void log(MemorySegment message, int level, int feature) {
        try {
            String text = message.reinterpret(Long.MAX_VALUE).getString(0).strip();
            if (level >= LOG_LEVEL_VERBOSE || USUAL_ERRORS.stream().anyMatch(text::contains)) {
                Sunflower.LOGGER.debug("NGX: {}", text);
            } else if (text.toLowerCase(Locale.ROOT).contains("error")) {
                Sunflower.LOGGER.warn("NGX: {}", text);
            } else {
                Sunflower.LOGGER.info("NGX: {}", text);
            }
        } catch (Throwable ignored) {
            // A message lost is better than a crash inside the driver.
        }
    }

    private void shutdown(NgxLibrary ready) {
        try {
            ready.shutdown(this.ctx.vkDevice().address());
        } catch (IllegalStateException e) {
            Sunflower.LOGGER.warn("Shutting down NGX failed", e);
        }
    }

    /** Queued after the features, whose release has to come first. */
    @Override
    public void close() {
        if (this.closed || this.library == null) {
            return;
        }

        this.closed = true;
        NgxLibrary ready = this.library;
        NgxParameters finished = this.capabilities;
        this.ctx.queueForDestroy(() -> {
            finished.close();
            this.shutdown(ready);
        });
    }
}
