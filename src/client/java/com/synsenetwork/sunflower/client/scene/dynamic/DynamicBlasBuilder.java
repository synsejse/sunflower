package com.synsenetwork.sunflower.client.scene.dynamic;

import com.synsenetwork.sunflower.client.scene.GeometryFlags;
import com.synsenetwork.sunflower.client.scene.TlasBuilder;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Uploads a frame's {@link DynamicMesh}, sorted by bucket, and rebuilds up to two BLASes per instance mask from it, one
 * of one-sided and one of two-sided triangles. Buffers and structures only grow, and each frame in flight has its own.
 */
final class DynamicBlasBuilder implements AutoCloseable {
    private static final int[] MASKS = {
            TlasBuilder.MASK_OPAQUE, TlasBuilder.MASK_TRANSLUCENT, TlasBuilder.MASK_OUT_OF_VIEW,
            TlasBuilder.MASK_HAND, TlasBuilder.MASK_HAND_TRANSLUCENT};
    private static final int CULL_MODES = 2;
    private static final int BLAS_SLOTS = MASKS.length * CULL_MODES;
    private static final int MIN_VERTEX_CAPACITY = 1 << 14;

    /** Snapshot of the last frame's triangles and the GPU bytes held across all in-flight slots. */
    record Stats(long triangleCount, long structureBytes, long geometryBytes, long scratchBytes) {
    }

    private static final class Slot {
        private final AccelerationStructure[] structures = new AccelerationStructure[BLAS_SLOTS];
        private int vertexCapacity;
        private SunflowerBuffer vertices;
        private SunflowerBuffer previousPositions;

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

    private final SunflowerVulkanContext ctx;
    private final BlasBatch batch;
    private final Slot[] slots = new Slot[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private long lastTriangleCount;
    private boolean closed;

    DynamicBlasBuilder(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.batch = new BlasBatch(ctx,
                KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR,
                DynamicMesh.VERTEX_BYTES);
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

        return new Stats(this.lastTriangleCount, structureBytes, geometryBytes, this.batch.scratchBytes());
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
        List<DynamicBlas> blases = new ArrayList<>(BLAS_SLOTS);
        for (int maskIndex = 0; maskIndex < MASKS.length; maskIndex++) {
            int mask = MASKS[maskIndex];
            for (int cullIndex = 0; cullIndex < CULL_MODES; cullIndex++) {
                boolean twoSided = cullIndex == 1;
                List<DynamicBlas.Geometry> group = geometries.stream()
                        .filter(geometry -> geometry.bucket().mask() == mask
                                && ((geometry.bucket().flags() & GeometryFlags.TWO_SIDED) != 0) == twoSided)
                        .toList();
                if (!group.isEmpty()) {
                    blases.add(this.prepare(slot, maskIndex * CULL_MODES + cullIndex, mask, twoSided, group));
                }
            }
        }

        this.batch.record(cb);
        return blases;
    }

    private void growBuffers(Slot slot, int vertexCapacity) {
        slot.closeBuffers();
        slot.vertexCapacity = vertexCapacity;

        int readByAddress = VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
        int buildInput = KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        slot.vertices = SunflowerBuffer.hostVisible(this.ctx, "dynamic vertices",
                (long) vertexCapacity * DynamicMesh.VERTEX_BYTES, readByAddress | buildInput);
        slot.previousPositions = SunflowerBuffer.hostVisible(this.ctx, "dynamic previous positions",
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

        long uploaded = 0;
        IntBuffer vertices = slot.vertices.mapped().asIntBuffer();
        FloatBuffer previousPositions = slot.previousPositions.mapped().asFloatBuffer();
        for (int run = 0; run < mesh.runCount(); run++) {
            int source = mesh.runStart(run);
            int count = mesh.runEnd(run) - source;
            int target = nextVertices[mesh.runBucket(run)];
            nextVertices[mesh.runBucket(run)] += count;

            uploaded += (long) count * DynamicMesh.VERTEX_BYTES;
            vertices.put(target * DynamicMesh.VERTEX_INTS, mesh.vertices(),
                    source * DynamicMesh.VERTEX_INTS, count * DynamicMesh.VERTEX_INTS);
            if (!mesh.buckets().get(mesh.runBucket(run)).needsMotion()) {
                continue;
            }
            uploaded += (long) count * DynamicMesh.POSITION_BYTES;
            previousPositions.put(target * DynamicMesh.POSITION_FLOATS, mesh.previousPositions(),
                    source * DynamicMesh.POSITION_FLOATS, count * DynamicMesh.POSITION_FLOATS);
        }

        this.ctx.profiler.upload("dynamic upload bytes", uploaded);
        return geometries;
    }

    private DynamicBlas prepare(Slot slot, int slotIndex, int mask, boolean twoSided,
                                List<DynamicBlas.Geometry> geometries) {
        List<BlasBatch.Geometry> triangles = geometries.stream()
                .map(geometry -> new BlasBatch.Geometry(geometry.bucket().layer(),
                        slot.vertices.address + (long) geometry.firstVertex() * DynamicMesh.VERTEX_BYTES,
                        geometry.vertexCount(), geometry.triangleCount(), 0,
                        KHRAccelerationStructure.VK_INDEX_TYPE_NONE_KHR))
                .toList();
        BlasBatch.Sizes sizes = this.batch.measure(triangles);

        long neededBytes = sizes.structureBytes();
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

        this.batch.build(structure, triangles, sizes);
        return new DynamicBlas(structure, mask, twoSided, slot.vertices.address, slot.previousPositions.address,
                geometries);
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
        this.batch.close();
    }
}
