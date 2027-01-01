package com.synsenetwork.sunflower.client.gpu.pipeline;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.CRC32C;

/**
 * The Vulkan pipeline cache that all of our pipelines are created with, kept in a file from one run to the next, so
 * that the driver compiles each shader once. Only the GPU and driver that wrote a file read it: its name holds both,
 * and what Vulkan wrote at its start is compared again, with a checksum against a file that was cut short.
 *
 * <p>Vulkan locks the cache itself, so the worker of {@link ShaderPipelines} may create pipelines while the render
 * thread does. {@link #close} is for the render thread, once that worker has stopped.
 */
public final class PipelineCache implements AutoCloseable {
    private static final int MAX_FILE_BYTES = 128 << 20;
    /** {@code VkPipelineCacheHeaderVersionOne}: its size, version, vendor and device as ints, then the cache UUID. */
    private static final int HEADER_BYTES = 4 * Integer.BYTES + VK12.VK_UUID_SIZE;
    /** The game test's launcher empties the game directory, so it names another one. */
    private static final String DIRECTORY_PROPERTY = "sunflower.pipelineCacheDir";
    private static final double NANOS_PER_MILLISECOND = 1e6;

    private final Gpu gpu;
    private final Path file;
    private final LongAdder creationNanos = new LongAdder();
    private final LongAdder createdCount = new LongAdder();
    private final long loadNanos;
    /** {@code VK_NULL_HANDLE} if Vulkan made none, which only costs the time it would have saved. */
    private long handle;

    public PipelineCache(Gpu gpu, VkPhysicalDeviceProperties properties) {
        long start = System.nanoTime();
        this.gpu = gpu;

        byte[] cacheUuid = new byte[VK12.VK_UUID_SIZE];
        properties.pipelineCacheUUID().get(cacheUuid);
        Path gameDirectory = FabricLoader.getInstance().getGameDir().resolve(".cache/sunflower");
        this.file = Path.of(System.getProperty(DIRECTORY_PROPERTY, gameDirectory.toString()))
                .resolve("%x-%x-%x-%s.bin".formatted(
                        properties.vendorID(), properties.deviceID(), properties.driverVersion(),
                        HexFormat.of().formatHex(cacheUuid)));

        ByteBuffer saved = this.read(properties, cacheUuid);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
            LongBuffer pCache = stack.mallocLong(1);

            int result = VK12.vkCreatePipelineCache(gpu.vkDevice(), info.pInitialData(saved), null, pCache);
            if (result != VK12.VK_SUCCESS && saved != null) {
                result = VK12.vkCreatePipelineCache(gpu.vkDevice(), info.pInitialData(null), null, pCache);
            }

            if (result == VK12.VK_SUCCESS) {
                this.handle = pCache.get(0);
            } else {
                Sunflower.LOGGER.warn("No pipeline cache (VkResult {}), pipelines are compiled anew", result);
            }
        } finally {
            MemoryUtil.memFree(saved);
        }

        this.loadNanos = System.nanoTime() - start;
    }

    /** The cache as it was saved, for the caller to free, or {@code null} if there is none that this GPU can take. */
    private @Nullable ByteBuffer read(VkPhysicalDeviceProperties properties, byte[] cacheUuid) {
        try {
            if (!Files.isRegularFile(this.file) || Files.size(this.file) > MAX_FILE_BYTES) {
                return null;
            }

            // The cache, then its checksum.
            byte[] bytes = Files.readAllBytes(this.file);
            int cacheBytes = bytes.length - Integer.BYTES;
            if (cacheBytes < HEADER_BYTES) {
                return null;
            }

            ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            CRC32C checksum = new CRC32C();
            checksum.update(bytes, 0, cacheBytes);
            if (header.getInt(cacheBytes) != (int) checksum.getValue()
                    || header.getInt() != HEADER_BYTES
                    || header.getInt() != VK12.VK_PIPELINE_CACHE_HEADER_VERSION_ONE
                    || header.getInt() != properties.vendorID()
                    || header.getInt() != properties.deviceID()
                    || !header.slice(header.position(), cacheUuid.length).equals(ByteBuffer.wrap(cacheUuid))) {
                return null;
            }

            Sunflower.LOGGER.info("Loaded {} bytes of Vulkan pipeline cache", cacheBytes);
            return MemoryUtil.memAlloc(cacheBytes).put(bytes, 0, cacheBytes).flip();
        } catch (IOException e) {
            Sunflower.LOGGER.warn("Ignoring unreadable pipeline cache", e);
            return null;
        }
    }

    public long handle() {
        return this.handle;
    }

    /** Counts a pipeline that has just been created. Any thread. */
    public void recordCreation(String label, long startNanos) {
        long nanos = System.nanoTime() - startNanos;
        this.creationNanos.add(nanos);
        this.createdCount.increment();
        Sunflower.LOGGER.debug("Pipeline {} took {} us", label, TimeUnit.NANOSECONDS.toMicros(nanos));
    }

    public void logTotals() {
        Sunflower.LOGGER.info("Created {} Vulkan pipelines in {} ms summed over threads, cache setup {} ms",
                this.createdCount.sum(),
                String.format(Locale.ROOT, "%.1f", this.creationNanos.sum() / NANOS_PER_MILLISECOND),
                String.format(Locale.ROOT, "%.1f", this.loadNanos / NANOS_PER_MILLISECOND));
    }

    /** Writes beside the file and moves over it, so that a crash on the way leaves the old one. */
    private void save() throws IOException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pSize = stack.mallocPointer(1);
            int result = VK12.vkGetPipelineCacheData(this.gpu.vkDevice(), this.handle, pSize, null);
            if (result != VK12.VK_SUCCESS || pSize.get(0) < HEADER_BYTES
                    || pSize.get(0) > MAX_FILE_BYTES - Integer.BYTES) {
                return;
            }

            ByteBuffer cache = MemoryUtil.memAlloc((int) pSize.get(0));
            try {
                if (VK12.vkGetPipelineCacheData(this.gpu.vkDevice(), this.handle, pSize, cache) != VK12.VK_SUCCESS) {
                    return;
                }

                int cacheBytes = (int) pSize.get(0);
                byte[] bytes = new byte[cacheBytes + Integer.BYTES];
                cache.get(bytes, 0, cacheBytes);
                CRC32C checksum = new CRC32C();
                checksum.update(bytes, 0, cacheBytes);
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(cacheBytes, (int) checksum.getValue());

                Files.createDirectories(this.file.getParent());
                Path unfinished = Files.createTempFile(this.file.getParent(), "pipelines", ".tmp");
                try {
                    Files.write(unfinished, bytes);
                    Files.move(unfinished, this.file,
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(unfinished);
                }
            } finally {
                MemoryUtil.memFree(cache);
            }
        }
    }

    @Override
    public void close() {
        if (this.handle == VK12.VK_NULL_HANDLE) {
            return;
        }

        try {
            this.save();
        } catch (IOException e) {
            Sunflower.LOGGER.warn("Could not save the pipeline cache", e);
        } finally {
            long cache = this.handle;
            this.handle = VK12.VK_NULL_HANDLE;
            this.gpu.queueForDestroy(() -> VK12.vkDestroyPipelineCache(this.gpu.vkDevice(), cache, null));
        }
    }
}
