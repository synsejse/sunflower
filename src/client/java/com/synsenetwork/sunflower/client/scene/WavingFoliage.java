package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import com.synsenetwork.sunflower.client.vk.AddressComputePipeline;
import com.synsenetwork.sunflower.client.vk.ScratchBuffer;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Moves the foliage near the camera in the wind. Each frame a shader copies those vertices out of vanilla's buffers,
 * displaced, and their BLASes are refitted around them; everything further away keeps its resting {@link SectionBlas}.
 *
 * <p>Frames in flight share one copy, because the barriers around it order all of them on the same queue.
 */
public final class WavingFoliage implements AutoCloseable {
    /** {@code GeometryRecord.flags}, mirrored in {@code terrain.slang}. Follows those of {@link DynamicMaterial}. */
    static final int FLAG_WAVING = 16;

    public static final String SHADER = "waving_update";
    /** Of {@code WavingUpdate} in {@code waving_update.slang}. */
    public static final int PUSH_CONSTANT_BYTES = Wind.SIZE_BYTES + 32;

    private static final int VERTICES_PER_GROUP = 64;
    /** Waves have faded out at this distance, {@code WAVE_END} in {@code waving.slang}. */
    private static final double REACH_BLOCKS = 48;
    /** How much further away a section has to be to stop than to start, so that none keeps switching. */
    private static final double HYSTERESIS_BLOCKS = 8;
    private static final int MAX_QUADS = 1 << 18;
    private static final int MAX_STARTS_PER_FRAME = 24;

    private static final int BUILD_FLAGS =
            KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                    | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR;

    /** Snapshot of how much moves and the GPU bytes held for it. */
    public record Stats(int sectionCount, long triangleCount, long bytes) {
    }

    /** A section's foliage in motion. {@code layers} are those of its {@link SectionBlas}, but in {@code vertices}. */
    record Moving(AccelerationStructure structure, VkBufferAlloc vertices, List<SectionGeometry.Layer> layers,
                  long buildScratchBytes, long updateScratchBytes) {
        private void close() {
            this.structure.close();
            this.vertices.close();
        }
    }

    private record Candidate(SectionBlas blas, double distance) {
    }

    /** @param starts whether the structure has never been built, so there is nothing to refit yet */
    private record Update(SectionBlas rest, Moving moving, boolean starts) {
        private long scratchBytes() {
            return this.starts ? this.moving.buildScratchBytes : this.moving.updateScratchBytes;
        }
    }

    private final VkContext ctx;
    private final ScratchBuffer scratch;
    /** By {@link SectionBlas#layers()}, the one part of it that compaction doesn't replace. */
    private Map<List<SectionGeometry.Layer>, Moving> moving = new IdentityHashMap<>();

    public WavingFoliage(VkContext ctx) {
        this.ctx = ctx;
        this.scratch = new ScratchBuffer(ctx);
    }

    /** What to trace in place of a section's BLAS this frame, or {@code null} if it is at rest. */
    @Nullable Moving moving(SectionBlas blas) {
        return blas.waving() ? this.moving.get(blas.layers()) : null;
    }

    public Stats stats() {
        long triangleCount = 0;
        long bytes = this.scratch.sizeBytes();
        for (Moving section : this.moving.values()) {
            bytes += section.structure.sizeBytes + section.vertices.sizeBytes;
            for (SectionGeometry.Layer layer : section.layers) {
                triangleCount += layer.triangleCount();
            }
        }
        return new Stats(this.moving.size(), triangleCount, bytes);
    }

    /** Records this frame's movement. Requires an updated {@code sections} and a barrier before the TLAS build. */
    public void update(VkCommandBuffer cb, AddressComputePipeline pipeline, SectionBlasManager sections, Wind wind,
                       Vec3 camera) {
        List<Update> updates = wind.isStill() ? List.of() : this.select(sections, camera);

        Map<List<SectionGeometry.Layer>, Moving> next = new IdentityHashMap<>();
        for (Update update : updates) {
            next.put(update.rest.layers(), update.moving);
        }
        this.moving.forEach((layers, section) -> {
            if (!next.containsKey(layers)) {
                section.close();
            }
        });
        this.moving = next;
        if (updates.isEmpty()) {
            return;
        }

        this.displace(cb, pipeline, updates, wind, camera);
        this.ctx.memoryBarrier(cb);
        this.refit(cb, sections, updates);
    }

    /** Picks the nearest foliage, preferring what moves already. */
    private List<Update> select(SectionBlasManager sections, Vec3 camera) {
        List<Candidate> candidates = new ArrayList<>();
        for (List<SectionBlas> section : sections.sections()) {
            for (SectionBlas blas : section) {
                if (!blas.waving()) {
                    continue;
                }

                double distance = this.distance(blas.origin(), camera)
                        - (this.moving.containsKey(blas.layers()) ? HYSTERESIS_BLOCKS : 0);
                if (distance < REACH_BLOCKS) {
                    candidates.add(new Candidate(blas, distance));
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(Candidate::distance));

        List<Update> updates = new ArrayList<>();
        int quadCount = 0;
        int starts = 0;
        for (Candidate candidate : candidates) {
            SectionBlas blas = candidate.blas;
            for (SectionGeometry.Layer layer : blas.layers()) {
                quadCount += layer.quadCount();
            }
            if (quadCount > MAX_QUADS) {
                break;
            }

            Moving existing = this.moving.get(blas.layers());
            if (existing != null) {
                updates.add(new Update(blas, existing, false));
            } else if (starts++ < MAX_STARTS_PER_FRAME) {
                updates.add(new Update(blas, this.create(sections, blas), true));
            }
        }
        return updates;
    }

    /** From the camera to the nearest point of a section. */
    private double distance(BlockPos origin, Vec3 camera) {
        double x = camera.x - Math.clamp(camera.x, origin.getX(), origin.getX() + SectionPos.SECTION_SIZE);
        double y = camera.y - Math.clamp(camera.y, origin.getY(), origin.getY() + SectionPos.SECTION_SIZE);
        double z = camera.z - Math.clamp(camera.z, origin.getZ(), origin.getZ() + SectionPos.SECTION_SIZE);
        return Math.sqrt(Mth.lengthSquared(x, y, z));
    }

    private Moving create(SectionBlasManager sections, SectionBlas rest) {
        int vertexCount = rest.layers().stream().mapToInt(SectionGeometry.Layer::vertexCount).sum();
        int usage = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        VkBufferAlloc vertices = VkBufferAlloc.deviceLocal(
                this.ctx, "waving vertices", (long) vertexCount * SectionGeometry.VERTEX_BYTES, usage);

        List<SectionGeometry.Layer> layers = new ArrayList<>(rest.layers().size());
        int firstVertex = 0;
        for (SectionGeometry.Layer layer : rest.layers()) {
            layers.add(new SectionGeometry.Layer(
                    layer.layer(), vertices.address, firstVertex, layer.firstQuad(), layer.quadCount()));
            firstVertex += layer.vertexCount();
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var geometries = VkAccelerationStructureGeometryKHR.calloc(layers.size(), stack);
            IntBuffer triangles = stack.mallocInt(layers.size());
            for (int i = 0; i < layers.size(); i++) {
                this.describeGeometry(geometries.get(i), layers.get(i), sections);
                triangles.put(i, layers.get(i).triangleCount());
            }

            var info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack);
            this.describeBuild(info, geometries, true);
            var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, triangles, sizes);

            var structure = new AccelerationStructure(this.ctx, "waving BLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR,
                    sizes.accelerationStructureSize());
            return new Moving(structure, vertices, layers, this.ctx.alignScratch(sizes.buildScratchSize()),
                    this.ctx.alignScratch(sizes.updateScratchSize()));
        }
    }

    private void displace(VkCommandBuffer cb, AddressComputePipeline pipeline, List<Update> updates, Wind wind,
                          Vec3 camera) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Mirrored by WavingUpdate in waving_update.slang. The wind is the same for all.
            ByteBuffer push = stack.malloc(16, PUSH_CONSTANT_BYTES);
            wind.write(push, 0);

            pipeline.bind(cb);
            for (Update update : updates) {
                BlockPos origin = update.rest.origin();
                push.putFloat(Wind.SIZE_BYTES, (float) (origin.getX() - camera.x))
                        .putFloat(Wind.SIZE_BYTES + 4, (float) (origin.getY() - camera.y))
                        .putFloat(Wind.SIZE_BYTES + 8, (float) (origin.getZ() - camera.z));

                for (int i = 0; i < update.moving.layers.size(); i++) {
                    SectionGeometry.Layer target = update.moving.layers.get(i);
                    push.putInt(Wind.SIZE_BYTES + 12, target.vertexCount())
                            .putLong(Wind.SIZE_BYTES + 16, update.rest.layers().get(i).vertexAddress())
                            .putLong(Wind.SIZE_BYTES + 24, target.vertexAddress());
                    pipeline.dispatch(cb, push, (target.vertexCount() + VERTICES_PER_GROUP - 1) / VERTICES_PER_GROUP);
                }
            }
        }
    }

    /** Records all builds in one Vulkan call so the driver can run them side by side. */
    private void refit(VkCommandBuffer cb, SectionBlasManager sections, List<Update> updates) {
        long scratchAddress = this.scratch.address(updates.stream().mapToLong(Update::scratchBytes).sum());
        int geometryCount = updates.stream().mapToInt(update -> update.moving.layers.size()).sum();

        // Too large for LWJGL's thread stack.
        PointerBuffer pRanges = MemoryUtil.memAllocPointer(updates.size());
        try (var infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(updates.size());
             var geometries = VkAccelerationStructureGeometryKHR.calloc(geometryCount);
             var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(geometryCount)) {
            int next = 0;
            for (int i = 0; i < updates.size(); i++) {
                Update update = updates.get(i);
                int first = next;
                for (SectionGeometry.Layer layer : update.moving.layers) {
                    this.describeGeometry(geometries.get(next), layer, sections);
                    ranges.get(next).primitiveCount(layer.triangleCount());
                    next++;
                }

                long structure = update.moving.structure.handle;
                this.describeBuild(infos.get(i), geometries.slice(first, next - first), update.starts);
                infos.get(i).srcAccelerationStructure(update.starts ? VK12.VK_NULL_HANDLE : structure)
                        .dstAccelerationStructure(structure);
                infos.get(i).scratchData().deviceAddress(scratchAddress);
                pRanges.put(i, ranges.address(first));
                scratchAddress += update.scratchBytes();
            }

            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, infos, pRanges);
        } finally {
            MemoryUtil.memFree(pRanges);
        }
    }

    private void describeBuild(VkAccelerationStructureBuildGeometryInfoKHR info,
                               VkAccelerationStructureGeometryKHR.Buffer geometries, boolean starts) {
        info.sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(BUILD_FLAGS)
                .mode(starts
                        ? KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR
                        : KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR)
                .geometryCount(geometries.remaining())
                .pGeometries(geometries);
    }

    private void describeGeometry(VkAccelerationStructureGeometryKHR geometry, SectionGeometry.Layer layer,
                                  SectionBlasManager sections) {
        geometry.sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(layer.layer() == ChunkSectionLayer.SOLID
                        ? KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR : 0);

        var triangles = geometry.geometry().triangles().sType$Default()
                .vertexFormat(VK12.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(SectionGeometry.VERTEX_BYTES)
                .maxVertex(layer.vertexCount() - 1)
                .indexType(VK12.VK_INDEX_TYPE_UINT32);
        triangles.vertexData().deviceAddress(layer.vertexAddress());
        triangles.indexData().deviceAddress(sections.quadIndexAddress(layer.quadCount()));
    }

    /** Lets everything come to rest, as {@link SectionBlasManager#clear} has to as well. */
    public void clear() {
        this.moving.values().forEach(Moving::close);
        this.moving.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.scratch.close();
    }
}
