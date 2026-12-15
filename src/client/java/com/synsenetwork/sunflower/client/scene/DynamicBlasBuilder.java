package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import com.synsenetwork.sunflower.client.vk.ScratchBuffer;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Uploads a frame's {@link DynamicMesh}, sorted by bucket, and rebuilds one BLAS per instance mask from it. Buffers
 * and structures only grow, and each frame in flight has its own.
 */
final class DynamicBlasBuilder implements AutoCloseable {
    private static final int[] MASKS = {
            TlasBuilder.MASK_OPAQUE, TlasBuilder.MASK_TRANSLUCENT, TlasBuilder.MASK_SHADOW_ONLY};
    private static final int CULL_MODES = 2;
    private static final int BLAS_SLOTS = MASKS.length * CULL_MODES;
    private static final int MIN_VERTEX_CAPACITY = 1 << 14;

    /** Snapshot of the last frame's triangles and the GPU bytes held across all in-flight slots. */
    record Stats(long triangleCount, long structureBytes, long geometryBytes, long scratchBytes) {
    }

    /** A BLAS whose build command has not yet been recorded. */
    private record Build(DynamicBlas blas, long scratchSizeBytes) {
    }

    private static final class Slot {
        private final AccelerationStructure[] structures = new AccelerationStructure[BLAS_SLOTS];
        private int vertexCapacity;
        private VkBufferAlloc vertices;
        private VkBufferAlloc previousPositions;

        private void closeBuffers() {
            if (this.vertices == null) {
                return;
            }

            this.vertices.close();
            this.previousPositions.close();
            this.vertices = null;
            this.previousPositions = null;
            this.vertexCapacity = 0;
        }
    }

    private final VkContext ctx;
    private final ScratchBuffer scratch;
    private final Slot[] slots = new Slot[VkContext.FRAMES_IN_FLIGHT];
    private long lastTriangleCount;
    private boolean closed;

    DynamicBlasBuilder(VkContext ctx) {
        this.ctx = ctx;
        this.scratch = new ScratchBuffer(ctx);
        for (int i = 0; i < this.slots.length; i++) {
            this.slots[i] = new Slot();
        }
    }

    Stats stats() {
        long structureBytes = 0;
        long geometryBytes = 0;

        for (Slot slot : this.slots) {
            for (AccelerationStructure structure : slot.structures) {
                structureBytes += structure != null ? structure.sizeBytes : 0;
            }
            if (slot.vertices != null) {
                geometryBytes += slot.vertices.sizeBytes + slot.previousPositions.sizeBytes;
            }
        }

        return new Stats(this.lastTriangleCount, structureBytes, geometryBytes, this.scratch.sizeBytes());
    }

    /** Records the builds and returns the non-empty BLASes, valid for this frame. */
    List<DynamicBlas> build(VkCommandBuffer cb, int frame, DynamicMesh mesh) {
        int vertexCount = mesh.vertexCount();
        this.lastTriangleCount = vertexCount / DynamicMesh.VERTICES_PER_TRIANGLE;
        if (vertexCount == 0) {
            return List.of();
        }

        Slot slot = this.slots[frame];
        if (slot.vertexCapacity < vertexCount) {
            this.growBuffers(slot, Math.max(MIN_VERTEX_CAPACITY, vertexCount + vertexCount / 2));
        }

        List<DynamicBlas.Geometry> geometries = this.upload(slot, mesh);
        List<Build> builds = new ArrayList<>(BLAS_SLOTS);
        for (int maskIndex = 0; maskIndex < MASKS.length; maskIndex++) {
            int mask = MASKS[maskIndex];
            for (int cullIndex = 0; cullIndex < CULL_MODES; cullIndex++) {
                boolean twoSided = cullIndex == 1;
                List<DynamicBlas.Geometry> group = geometries.stream()
                        .filter(geometry -> geometry.bucket().mask() == mask
                                && ((geometry.bucket().flags() & DynamicMaterial.FLAG_TWO_SIDED) != 0) == twoSided)
                        .toList();
                if (!group.isEmpty()) {
                    builds.add(this.prepare(slot, maskIndex * CULL_MODES + cullIndex, mask, twoSided, group));
                }
            }
        }

        this.record(cb, builds);
        return builds.stream().map(Build::blas).toList();
    }

    private void growBuffers(Slot slot, int vertexCapacity) {
        slot.closeBuffers();
        slot.vertexCapacity = vertexCapacity;

        int readByAddress = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
        int buildInput = KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        slot.vertices = VkBufferAlloc.hostVisible(this.ctx, "dynamic vertices",
                (long) vertexCapacity * DynamicMesh.VERTEX_BYTES, readByAddress | buildInput);
        slot.previousPositions = VkBufferAlloc.hostVisible(this.ctx, "dynamic previous positions",
                (long) vertexCapacity * DynamicMesh.POSITION_BYTES, readByAddress);
    }

    /** Gathers each bucket's runs into one range of the buffers; geometry {@code i} is the mesh's bucket {@code i}. */
    private List<DynamicBlas.Geometry> upload(Slot slot, DynamicMesh mesh) {
        int bucketCount = mesh.buckets().size();
        int[] bucketVertexCounts = new int[bucketCount];
        for (int run = 0; run < mesh.runCount(); run++) {
            bucketVertexCounts[mesh.runBucket(run)] += mesh.runEnd(run) - mesh.runStart(run);
        }

        List<DynamicBlas.Geometry> geometries = new ArrayList<>(bucketCount);
        int[] nextVertices = new int[bucketCount];
        int firstVertex = 0;
        for (int bucket = 0; bucket < bucketCount; bucket++) {
            nextVertices[bucket] = firstVertex;
            int triangleCount = bucketVertexCounts[bucket] / DynamicMesh.VERTICES_PER_TRIANGLE;
            // A bucket stays empty if everything submitted to it was incomplete.
            if (triangleCount > 0) {
                geometries.add(new DynamicBlas.Geometry(mesh.buckets().get(bucket), firstVertex, triangleCount));
            }
            firstVertex += bucketVertexCounts[bucket];
        }

        IntBuffer vertices = slot.vertices.mapped().asIntBuffer();
        FloatBuffer previousPositions = slot.previousPositions.mapped().asFloatBuffer();
        for (int run = 0; run < mesh.runCount(); run++) {
            int source = mesh.runStart(run);
            int count = mesh.runEnd(run) - source;
            int target = nextVertices[mesh.runBucket(run)];
            nextVertices[mesh.runBucket(run)] += count;

            vertices.put(target * DynamicMesh.VERTEX_INTS, mesh.vertices(),
                    source * DynamicMesh.VERTEX_INTS, count * DynamicMesh.VERTEX_INTS);
            previousPositions.put(target * DynamicMesh.POSITION_FLOATS, mesh.previousPositions(),
                    source * DynamicMesh.POSITION_FLOATS, count * DynamicMesh.POSITION_FLOATS);
        }

        return geometries;
    }

    private Build prepare(Slot slot, int slotIndex, int mask, boolean twoSided, List<DynamicBlas.Geometry> geometries) {
        try (MemoryStack stack = MemoryStack.stackPush();
             var descriptions = VkAccelerationStructureGeometryKHR.calloc(geometries.size())) {
            IntBuffer triangles = stack.mallocInt(geometries.size());
            for (int i = 0; i < geometries.size(); i++) {
                this.describeGeometry(descriptions.get(i), geometries.get(i), slot.vertices.address);
                triangles.put(i, geometries.get(i).triangleCount());
            }

            var info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack);
            this.describeBuild(info, descriptions);

            var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, triangles, sizes);

            long neededBytes = sizes.accelerationStructureSize();
            AccelerationStructure structure = slot.structures[slotIndex];
            if (structure == null || structure.sizeBytes < neededBytes) {
                if (structure != null) {
                    structure.close();
                }
                structure = new AccelerationStructure(this.ctx, "dynamic BLAS",
                        KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR,
                        neededBytes + neededBytes / 2);
                slot.structures[slotIndex] = structure;
            }

            DynamicBlas blas = new DynamicBlas(structure, mask, twoSided, slot.vertices.address,
                    slot.previousPositions.address, geometries);
            return new Build(blas, this.ctx.alignScratch(sizes.buildScratchSize()));
        }
    }

    /** Records all builds in one Vulkan call so the driver can run them side by side. */
    private void record(VkCommandBuffer cb, List<Build> builds) {
        long scratchAddress = this.scratch.address(builds.stream().mapToLong(Build::scratchSizeBytes).sum());
        int geometryCount = builds.stream().mapToInt(build -> build.blas.geometries().size()).sum();

        try (MemoryStack stack = MemoryStack.stackPush();
             var geometries = VkAccelerationStructureGeometryKHR.calloc(geometryCount);
             var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(geometryCount)) {
            var infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(builds.size(), stack);
            PointerBuffer pRanges = stack.mallocPointer(builds.size());

            int next = 0;
            for (int i = 0; i < builds.size(); i++) {
                DynamicBlas blas = builds.get(i).blas;
                int first = next;
                for (DynamicBlas.Geometry geometry : blas.geometries()) {
                    this.describeGeometry(geometries.get(next), geometry, blas.vertexAddress());
                    ranges.get(next).primitiveCount(geometry.triangleCount());
                    next++;
                }

                this.describeBuild(infos.get(i), geometries.slice(first, blas.geometries().size()));
                infos.get(i).dstAccelerationStructure(blas.structure().handle);
                infos.get(i).scratchData().deviceAddress(scratchAddress);
                pRanges.put(i, ranges.address(first));
                scratchAddress += builds.get(i).scratchSizeBytes;
            }

            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, infos, pRanges);
        }
    }

    private void describeBuild(VkAccelerationStructureBuildGeometryInfoKHR info,
                               VkAccelerationStructureGeometryKHR.Buffer geometries) {
        info.sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
                .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(geometries.remaining())
                .pGeometries(geometries);
    }

    private void describeGeometry(VkAccelerationStructureGeometryKHR description, DynamicBlas.Geometry geometry,
                                  long vertexAddress) {
        description.sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(switch (geometry.bucket().layer()) {
                    case SOLID -> KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR;
                    // Rays add up the layers that they pass, so none of them may count twice.
                    case TRANSLUCENT -> KHRAccelerationStructure.VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR;
                    case CUTOUT -> 0;
                });

        var triangles = description.geometry().triangles().sType$Default()
                .vertexFormat(VK12.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(DynamicMesh.VERTEX_BYTES)
                .maxVertex(geometry.vertexCount() - 1)
                .indexType(KHRAccelerationStructure.VK_INDEX_TYPE_NONE_KHR);
        triangles.vertexData().deviceAddress(vertexAddress + (long) geometry.firstVertex() * DynamicMesh.VERTEX_BYTES);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        for (Slot slot : this.slots) {
            slot.closeBuffers();
            for (AccelerationStructure structure : slot.structures) {
                if (structure != null) {
                    structure.close();
                }
            }
        }
        this.scratch.close();
    }
}
