package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.scene.distant.DistantMesh;
import com.synsenetwork.sunflower.client.scene.distant.DistantTerrain;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicBlas;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicMesh;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.foliage.WavingFoliage;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.scene.material.TextureTable;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationScratchBuffer;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * Builds the camera-relative TLAS for each frame (preserving float precision far from world origin) and the
 * {@code GeometryRecord} table through which {@code terrain.slang} decodes hit vertices. Each in-flight slot
 * keeps the block origins and layer counts together so moving the eye needn't walk the meshes again.
 */
public final class TlasBuilder implements AutoCloseable {
    // Instance masks, mirrored in terrain.slang.
    public static final int MASK_OPAQUE = 1;
    public static final int MASK_TRANSLUCENT = 2;
    public static final int MASK_SHADOW_ONLY = 4;
    /** All that casts shadows, but waving foliage at rest. */
    static final int MASK_FOLIAGE_SHADOW = 8;
    /** The player's own hands, which only the rays of their own pass see: they are smaller and closer than they look. */
    public static final int MASK_HAND = 16;
    public static final int MASK_HAND_TRANSLUCENT = 32;

    // A BLAS contains at most one geometry per chunk layer. Fixed ranges keep other instances in place on edits.
    private static final int TERRAIN_STRIDE = ChunkSectionLayer.values().length;
    private static final int MIN_CAPACITY = 1024;
    private static final int INSTANCE_BYTES = 64;
    // Last column of VkTransformMatrixKHR (three float4 rows), then the float3 in terrain.slang's GeometryRecord.
    private static final int TRANSLATION_X = 12;
    private static final int TRANSLATION_Y = 28;
    private static final int TRANSLATION_Z = 44;
    private static final int RECORD_ORIGIN = 16;
    private static final int RECORD_BYTES = 64;
    private static final long NO_PREVIOUS_POSITIONS = 0;
    private static final long NO_MATERIAL_BUFFER = 0;
    private static final long NO_FACE_MAP = 0;

    /** Snapshot of TLAS instance count and GPU buffer bytes across all in-flight slots. */
    public record Stats(
            int instanceCount,
            long structureBytes,
            long instanceBufferBytes,
            long recordBufferBytes,
            long scratchBytes) {
    }

    private static final class Slot {
        private int instanceCapacity;
        private int recordCapacity;
        private SunflowerBuffer instances;
        private SunflowerBuffer records;
        private AccelerationStructure structure;
        private long scratchBytes;

        // What the buffers hold from this slot's last frame, which the next one only patches.
        private Vec3 camera;
        private long terrainRevision;
        private long foliageRevision;
        private long distantRevision;
        /** Distant meshes grow to the left of the terrain, sections and dynamic instances to the right. */
        private int terrainStart;
        private SectionBlas[] previous;
        private boolean[] wasMoving;
        /** Block coordinates stay integral until the camera is subtracted, even at the world border. */
        private int[] originX;
        private int[] originY;
        private int[] originZ;
        private int[] layerCounts;
        private int previousCount;

        private void close() {
            if (this.structure == null) {
                return;
            }

            this.instances.close();
            this.records.close();
            this.structure.close();
            this.instances = null;
            this.records = null;
            this.structure = null;
            this.instanceCapacity = 0;
            this.recordCapacity = 0;
            this.camera = null;
            this.previous = null;
            this.wasMoving = null;
            this.originX = null;
            this.originY = null;
            this.originZ = null;
            this.layerCounts = null;
            this.previousCount = 0;
        }
    }

    private final SunflowerVulkanContext ctx;
    private final AccelerationScratchBuffer scratch;
    private final Slot[] slots = new Slot[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private int lastInstanceCount;

    public TlasBuilder(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.scratch = new AccelerationScratchBuffer(ctx);
        for (int i = 0; i < this.slots.length; i++) {
            this.slots[i] = new Slot();
        }
    }

    /** Valid for this frame after {@link #build}. */
    public long structure(int frame) {
        return this.slots[frame].structure.handle;
    }

    /** Geometry records indexed by a hit's {@code instanceCustomIndex + geometryIndex}. */
    public SunflowerBuffer records(int frame) {
        return this.slots[frame].records;
    }

    public Stats stats() {
        long structureBytes = 0;
        long instanceBufferBytes = 0;
        long recordBufferBytes = 0;

        for (Slot slot : this.slots) {
            if (slot.structure == null) {
                continue;
            }
            structureBytes += slot.structure.sizeBytes;
            instanceBufferBytes += slot.instances.sizeBytes;
            recordBufferBytes += slot.records.sizeBytes;
        }

        return new Stats(this.lastInstanceCount, structureBytes, instanceBufferBytes, recordBufferBytes,
                this.scratch.sizeBytes());
    }

    /** All scenes must have recorded this frame's BLAS builds. */
    public void build(VkCommandBuffer cb, int frame, SectionBlasManager sections, WavingFoliage foliage,
                      DistantTerrain distant, DynamicScene dynamic, Vec3 camera) {
        List<DynamicBlas> dynamicBlases = dynamic.blases();
        List<DistantMesh> distantMeshes = distant.meshes();
        int terrainInstances = sections.instanceCount() + foliage.instanceCount();
        int terrainRecords = terrainInstances * TERRAIN_STRIDE;
        int distantRecords = distant.recordCount();
        int instanceCount = terrainInstances + distantMeshes.size() + dynamicBlases.size();
        int recordCount = terrainRecords + distantRecords;
        for (DynamicBlas blas : dynamicBlases) {
            recordCount += blas.geometries().size();
        }
        this.lastInstanceCount = instanceCount;
        Slot slot = this.slots[frame];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack)
                    .sType$Default()
                    .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR);
            geometry.geometry().instances().sType$Default();

            VkAccelerationStructureBuildGeometryInfoKHR.Buffer info = VkAccelerationStructureBuildGeometryInfoKHR
                    .calloc(1, stack)
                    .sType$Default()
                    .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
                    .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                    .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                    .geometryCount(1)
                    .pGeometries(geometry);

            if (slot.structure == null || slot.instanceCapacity < instanceCount || slot.recordCapacity < recordCount) {
                int instanceCapacity = Math.max(MIN_CAPACITY, Integer.highestOneBit(instanceCount) * 2);
                // Terrain reserves fixed ranges. Dynamic records are packed after them.
                this.grow(slot, info.get(0), instanceCapacity,
                        Math.max(instanceCapacity * 2, Integer.highestOneBit(recordCount) * 2));
            }
            ByteBuffer instances = slot.instances.mapped();
            ByteBuffer records = slot.records.mapped();
            // Leave room on both sides. Rebase only when one side has used up all its space.
            if (slot.camera == null || slot.terrainStart < distantMeshes.size()
                    || slot.terrainStart + terrainInstances + dynamicBlases.size() > slot.instanceCapacity) {
                slot.terrainStart = distantMeshes.size() + (slot.instanceCapacity - instanceCount) / 2;
                Arrays.fill(slot.previous, 0, slot.previousCount, null);
                slot.camera = null;
            }

            int first = slot.terrainStart - distantMeshes.size();
            this.writeDistant(slot, distant, first, camera, instances, records);
            this.writeTerrain(slot, sections, foliage, camera, instances, records);
            instances.position((slot.terrainStart + terrainInstances) * INSTANCE_BYTES);
            records.position(terrainRecords * RECORD_BYTES);
            this.writeDynamic(dynamicBlases, terrainRecords, instances, records);

            geometry.geometry().instances().data()
                    .deviceAddress(slot.instances.address + (long) first * INSTANCE_BYTES);
            info.dstAccelerationStructure(slot.structure.handle);
            info.scratchData().deviceAddress(this.scratch.address(slot.scratchBytes));

            VkAccelerationStructureBuildRangeInfoKHR.Buffer range =
                    VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(instanceCount);
            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, info, stack.pointers(range));
        }
    }

    private VkAccelerationStructureBuildSizesInfoKHR querySizes(
            MemoryStack stack, VkAccelerationStructureBuildGeometryInfoKHR info, int instanceCount) {
        VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                .sType$Default();
        KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info,
                stack.ints(instanceCount), sizes);
        return sizes;
    }

    private void grow(Slot slot, VkAccelerationStructureBuildGeometryInfoKHR info, int instanceCapacity,
                      int recordCapacity) {
        slot.close();
        slot.instanceCapacity = instanceCapacity;
        slot.recordCapacity = recordCapacity;
        slot.previous = new SectionBlas[instanceCapacity];
        slot.wasMoving = new boolean[instanceCapacity];
        slot.originX = new int[instanceCapacity];
        slot.originY = new int[instanceCapacity];
        slot.originZ = new int[instanceCapacity];
        slot.layerCounts = new int[instanceCapacity];

        int instanceUsage = VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        slot.instances = SunflowerBuffer.hostVisible(
                this.ctx, "TLAS instances", (long) instanceCapacity * INSTANCE_BYTES, instanceUsage);
        slot.records = SunflowerBuffer.hostVisible(
                this.ctx, "geometry records", (long) recordCapacity * RECORD_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAccelerationStructureBuildSizesInfoKHR sizes = this.querySizes(stack, info, instanceCapacity);
            slot.scratchBytes = sizes.buildScratchSize();
            slot.structure = new AccelerationStructure(this.ctx, "TLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR,
                    sizes.accelerationStructureSize());
        }
    }

    /**
     * Writes only what changed since this slot's last frame. A section that is the same only gets its new place
     * relative to the camera, and nothing is written while the camera and the scene stand.
     */
    private void writeTerrain(Slot slot, SectionBlasManager sections, WavingFoliage foliage, Vec3 camera,
                              ByteBuffer instances, ByteBuffer records) {
        boolean cameraMoved = !camera.equals(slot.camera);
        boolean terrainChanged = slot.camera == null || slot.terrainRevision != sections.revision();
        boolean foliageChanged = slot.camera == null || slot.foliageRevision != foliage.revision();
        if (!cameraMoved && !terrainChanged && !foliageChanged) {
            return;
        }

        slot.terrainRevision = sections.revision();
        slot.foliageRevision = foliage.revision();
        int count = sections.instanceCount();
        int nextMoving = count;

        for (int i = 0; i < count; i++) {
            SectionBlas blas = terrainChanged ? sections.instance(i) : slot.previous[i];
            boolean replaced = slot.previous[i] != blas;
            WavingFoliage.Moving moving = null;
            if (replaced || foliageChanged || slot.wasMoving[i]) {
                moving = foliage.moving(blas);
            }
            boolean changed = replaced || slot.wasMoving[i] != (moving != null);
            if (!changed && !cameraMoved && moving == null) {
                continue;
            }

            if (replaced) {
                slot.originX[i] = blas.origin().getX();
                slot.originY[i] = blas.origin().getY();
                slot.originZ[i] = blas.origin().getZ();
                slot.layerCounts[i] = blas.layers().size();
            }
            float x = (float) (slot.originX[i] - camera.x);
            float y = (float) (slot.originY[i] - camera.y);
            float z = (float) (slot.originZ[i] - camera.z);
            int firstRecord = i * TERRAIN_STRIDE;
            int layerCount = slot.layerCounts[i];

            if (changed) {
                // Foliage that moves is there twice, and takes its shadows from how it is at rest.
                int mask = switch (blas.kind()) {
                    case STILL -> MASK_OPAQUE | MASK_FOLIAGE_SHADOW;
                    case WAVING -> moving != null ? MASK_FOLIAGE_SHADOW : MASK_OPAQUE | MASK_FOLIAGE_SHADOW;
                    case TRANSLUCENT -> MASK_TRANSLUCENT;
                };
                instances.position((slot.terrainStart + i) * INSTANCE_BYTES);
                records.position(firstRecord * RECORD_BYTES);
                this.putInstance(instances, x, y, z, firstRecord, mask, 0, blas.structure());
                for (int layerIndex = 0; layerIndex < layerCount; layerIndex++) {
                    SectionGeometry.Layer layer = blas.layers().get(layerIndex);
                    this.putRecord(records, layer.bufferAddress(), NO_PREVIOUS_POSITIONS, x, y, z,
                            layer.firstVertex(), layer.layer(), TextureTable.BLOCK_ATLAS, 0,
                            blas.material(layerIndex), blas.materialAddress(layerIndex),
                            blas.faceMapAddress(layerIndex));
                }

                slot.previous[i] = blas;
                slot.wasMoving[i] = moving != null;
            } else if (cameraMoved) {
                this.translate(instances, (slot.terrainStart + i) * INSTANCE_BYTES, records, firstRecord,
                        layerCount, x, y, z);
            }

            if (moving == null) {
                continue;
            }

            // What moves is refitted every frame, so it comes after the terrain, whose places stay.
            int firstMovingRecord = nextMoving * TERRAIN_STRIDE;
            instances.position((slot.terrainStart + nextMoving) * INSTANCE_BYTES);
            records.position(firstMovingRecord * RECORD_BYTES);
            this.putInstance(instances, x, y, z, firstMovingRecord, MASK_OPAQUE, 0, moving.structure());
            for (int layerIndex = 0; layerIndex < layerCount; layerIndex++) {
                SectionGeometry.Layer layer = moving.layers().get(layerIndex);
                this.putRecord(records, layer.bufferAddress(), blas.layers().get(layerIndex).vertexAddress(),
                        x, y, z, layer.firstVertex(), layer.layer(), TextureTable.BLOCK_ATLAS,
                        GeometryFlags.WAVING, blas.material(layerIndex), blas.materialAddress(layerIndex),
                        NO_FACE_MAP);
            }
            nextMoving++;
        }

        if (nextMoving != count + foliage.instanceCount()) {
            throw new IllegalStateException("Moving foliage no longer matches the terrain");
        }

        if (count < slot.previousCount) {
            Arrays.fill(slot.previous, count, slot.previousCount, null);
        }
        slot.previousCount = count;
        slot.camera = camera;
    }

    /** Release the CPU references when the scene disappears, even if no more frames are traced. */
    public void clear() {
        for (Slot slot : this.slots) {
            slot.camera = null;
            if (slot.previousCount > 0) {
                Arrays.fill(slot.previous, 0, slot.previousCount, null);
                slot.previousCount = 0;
            }
        }
        this.lastInstanceCount = 0;
    }

    /** Distant records occupy the far end of the table, independent of both terrain and dynamic counts. */
    private void writeDistant(Slot slot, DistantTerrain distant, int first, Vec3 camera,
                              ByteBuffer instances, ByteBuffer records) {
        boolean unchanged = slot.camera != null && slot.distantRevision == distant.revision();
        if (unchanged && camera.equals(slot.camera)) {
            return;
        }

        slot.distantRevision = distant.revision();
        instances.position(first * INSTANCE_BYTES);
        int record = slot.recordCapacity - distant.recordCount();
        records.position(record * RECORD_BYTES);
        for (DistantMesh mesh : distant.meshes()) {
            float x = (float) (mesh.tile().x() - camera.x);
            float y = (float) -camera.y;
            float z = (float) (mesh.tile().z() - camera.z);
            if (unchanged) {
                int layers = mesh.layers().size();
                this.translate(instances, instances.position(), records, record, layers, x, y, z);
                instances.position(instances.position() + INSTANCE_BYTES);
                record += layers;
                continue;
            }

            int mask = mesh.translucent() ? MASK_TRANSLUCENT : MASK_OPAQUE | MASK_FOLIAGE_SHADOW;
            this.putInstance(instances, x, y, z, record, mask, 0, mesh.structure());
            for (int layerIndex = 0; layerIndex < mesh.layers().size(); layerIndex++) {
                SectionGeometry.Layer layer = mesh.layers().get(layerIndex);
                this.putRecord(records, layer.bufferAddress(), NO_PREVIOUS_POSITIONS, x, y, z, layer.firstVertex(),
                        layer.layer(), TextureTable.BLOCK_ATLAS, 0, SurfaceMaterial.UNKNOWN,
                        mesh.materialAddress(layerIndex), mesh.faceMapAddress(layerIndex));
                record++;
            }
        }
    }

    /** Camera motion changes only the translation column and the origin of each geometry. */
    private void translate(ByteBuffer instances, int translation, ByteBuffer records, int firstRecord, int layers,
                           float x, float y, float z) {
        instances.putFloat(translation + TRANSLATION_X, x)
                .putFloat(translation + TRANSLATION_Y, y)
                .putFloat(translation + TRANSLATION_Z, z);
        for (int layer = 0; layer < layers; layer++) {
            int origin = (firstRecord + layer) * RECORD_BYTES + RECORD_ORIGIN;
            records.putFloat(origin, x).putFloat(origin + Float.BYTES, y).putFloat(origin + 2 * Float.BYTES, z);
        }
    }

    private void writeDynamic(List<DynamicBlas> dynamicBlases, int recordIndex, ByteBuffer instances,
                              ByteBuffer records) {
        for (DynamicBlas blas : dynamicBlases) {
            int instanceFlags = blas.twoSided()
                    ? KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR
                    : 0;
            boolean castsShadow = blas.mask() == MASK_OPAQUE || blas.mask() == MASK_SHADOW_ONLY;
            int mask = castsShadow ? blas.mask() | MASK_FOLIAGE_SHADOW : blas.mask();
            this.putInstance(instances, 0, 0, 0, recordIndex, mask, instanceFlags, blas.structure());
            for (DynamicBlas.Geometry geometry : blas.geometries()) {
                DynamicMesh.Bucket bucket = geometry.bucket();
                this.putRecord(records, blas.vertexAddress(),
                        bucket.needsMotion() ? blas.previousPositionAddress() : NO_PREVIOUS_POSITIONS, 0, 0, 0,
                        geometry.firstVertex(), bucket.layer(), bucket.textureIndex(), bucket.flags(),
                        bucket.material(), NO_MATERIAL_BUFFER, NO_FACE_MAP);
                recordIndex++;
            }
        }
    }

    /** Writes a {@code VkAccelerationStructureInstanceKHR}. */
    private void putInstance(ByteBuffer instances, float x, float y, float z, int firstRecord, int mask, int flags,
                             AccelerationStructure structure) {
        instances.putFloat(1).putFloat(0).putFloat(0).putFloat(x);
        instances.putFloat(0).putFloat(1).putFloat(0).putFloat(y);
        instances.putFloat(0).putFloat(0).putFloat(1).putFloat(z);
        instances.putInt(firstRecord | mask << 24);
        instances.putInt(flags << 24);
        instances.putLong(structure.address);
    }

    /** Writes a {@code GeometryRecord}, mirrored in {@code terrain.slang}. */
    private void putRecord(ByteBuffer records, long vertexAddress, long previousPositionAddress, float x, float y,
                           float z, int firstVertex, ChunkSectionLayer layer, int textureIndex, int flags,
                           SurfaceMaterial material, long materialAddress, long faceMapAddress) {
        records.putLong(vertexAddress).putLong(previousPositionAddress);
        records.putFloat(x).putFloat(y).putFloat(z).putInt(firstVertex);
        records.putInt(layer.ordinal()).putInt(textureIndex).putInt(flags).putInt(material.ordinal());
        records.putLong(materialAddress).putLong(faceMapAddress);
    }

    @Override
    public void close() {
        for (Slot slot : this.slots) {
            slot.close();
        }
        this.scratch.close();
    }
}
