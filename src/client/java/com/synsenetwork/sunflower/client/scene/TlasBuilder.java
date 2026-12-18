package com.synsenetwork.sunflower.client.scene;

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
import java.util.List;

/**
 * Builds the camera-relative TLAS for each frame (preserving float precision far from world origin) and the
 * {@code GeometryRecord} table through which {@code terrain.slang} decodes hit vertices.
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

    private static final int MIN_CAPACITY = 1024;
    private static final int INSTANCE_BYTES = 64;
    private static final int RECORD_BYTES = 64;
    private static final long NO_PREVIOUS_POSITIONS = 0;
    private static final long NO_MATERIAL_BUFFER = 0;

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

    /** Both scenes must have recorded this frame's BLAS builds. */
    public void build(VkCommandBuffer cb, int frame, SectionBlasManager sections, WavingFoliage foliage,
                      DynamicScene dynamic, Vec3 camera) {
        List<DynamicBlas> dynamicBlases = dynamic.blases();
        int instanceCount = dynamicBlases.size();
        int recordCount = dynamicBlases.stream().mapToInt(blas -> blas.geometries().size()).sum();
        for (List<SectionBlas> section : sections.sections()) {
            instanceCount += section.size();
            for (SectionBlas blas : section) {
                // What moves is there twice, see write.
                boolean moves = foliage.moving(blas) != null;
                instanceCount += moves ? 1 : 0;
                recordCount += blas.layers().size() * (moves ? 2 : 1);
            }
        }
        this.lastInstanceCount = instanceCount;
        Slot slot = this.slots[frame];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
                    .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR);
            geometry.geometry().instances().sType$Default();

            var info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
                    .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
                    .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                    .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                    .geometryCount(1)
                    .pGeometries(geometry);

            if (slot.structure == null || slot.instanceCapacity < instanceCount || slot.recordCapacity < recordCount) {
                int instanceCapacity = Math.max(MIN_CAPACITY, Integer.highestOneBit(instanceCount) * 2);
                // A section has up to four instances with seven layers between them, dynamic BLASes any number of
                // geometries.
                this.grow(slot, info.get(0), instanceCapacity,
                        Math.max(instanceCapacity * 2, Integer.highestOneBit(recordCount) * 2));
            }
            this.write(slot, sections, foliage, dynamicBlases, camera);

            geometry.geometry().instances().data().deviceAddress(slot.instances.address);
            info.dstAccelerationStructure(slot.structure.handle);

            long scratchBytes = this.querySizes(stack, info.get(0), instanceCount).buildScratchSize();
            info.scratchData().deviceAddress(this.scratch.address(scratchBytes));

            var range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(instanceCount);
            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, info, stack.pointers(range));
        }
    }

    private VkAccelerationStructureBuildSizesInfoKHR querySizes(
            MemoryStack stack, VkAccelerationStructureBuildGeometryInfoKHR info, int instanceCount) {
        var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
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

        int instanceUsage = VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        slot.instances = SunflowerBuffer.hostVisible(
                this.ctx, "TLAS instances", (long) instanceCapacity * INSTANCE_BYTES, instanceUsage);
        slot.records = SunflowerBuffer.hostVisible(
                this.ctx, "geometry records", (long) recordCapacity * RECORD_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            slot.structure = new AccelerationStructure(this.ctx, "TLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR,
                    this.querySizes(stack, info, instanceCapacity).accelerationStructureSize());
        }
    }

    private void write(Slot slot, SectionBlasManager sections, WavingFoliage foliage, List<DynamicBlas> dynamicBlases,
                       Vec3 camera) {
        ByteBuffer instances = slot.instances.mapped();
        ByteBuffer records = slot.records.mapped();
        int recordIndex = 0;

        for (List<SectionBlas> section : sections.sections()) {
            for (SectionBlas blas : section) {
                float x = (float) (blas.origin().getX() - camera.x);
                float y = (float) (blas.origin().getY() - camera.y);
                float z = (float) (blas.origin().getZ() - camera.z);

                WavingFoliage.Moving moving = foliage.moving(blas);
                if (moving != null) {
                    this.putInstance(instances, x, y, z, recordIndex, MASK_OPAQUE, 0, moving.structure());
                    for (int i = 0; i < blas.layers().size(); i++) {
                        SectionGeometry.Layer layer = moving.layers().get(i);
                        this.putRecord(records, layer.bufferAddress(), blas.layers().get(i).vertexAddress(), x, y, z,
                                layer.firstVertex(), layer.layer(), TextureTable.BLOCK_ATLAS,
                                GeometryFlags.WAVING, SurfaceMaterial.UNKNOWN, blas.materialAddress(i));
                        recordIndex++;
                    }
                }

                int mask = switch (blas.kind()) {
                    case STILL -> MASK_OPAQUE | MASK_FOLIAGE_SHADOW;
                    // Foliage still takes its shadows from how it is at rest, see foliage.slang.
                    case WAVING -> moving != null ? MASK_FOLIAGE_SHADOW : MASK_OPAQUE | MASK_FOLIAGE_SHADOW;
                    case TRANSLUCENT -> MASK_TRANSLUCENT;
                };
                // No flags: vanilla's winding already matches Vulkan front-facing.
                this.putInstance(instances, x, y, z, recordIndex, mask, 0, blas.structure());
                for (int i = 0; i < blas.layers().size(); i++) {
                    SectionGeometry.Layer layer = blas.layers().get(i);
                    this.putRecord(records, layer.bufferAddress(), NO_PREVIOUS_POSITIONS, x, y, z,
                            layer.firstVertex(), layer.layer(), TextureTable.BLOCK_ATLAS, 0,
                            SurfaceMaterial.UNKNOWN, blas.materialAddress(i));
                    recordIndex++;
                }
            }
        }

        for (DynamicBlas blas : dynamicBlases) {
            int instanceFlags = blas.twoSided()
                    ? KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR
                    : 0;
            boolean castsShadow = blas.mask() == MASK_OPAQUE || blas.mask() == MASK_SHADOW_ONLY;
            int mask = castsShadow ? blas.mask() | MASK_FOLIAGE_SHADOW : blas.mask();
            this.putInstance(instances, 0, 0, 0, recordIndex, mask, instanceFlags, blas.structure());
            for (DynamicBlas.Geometry geometry : blas.geometries()) {
                DynamicMesh.Bucket bucket = geometry.bucket();
                this.putRecord(records, blas.vertexAddress(), blas.previousPositionAddress(), 0, 0, 0,
                        geometry.firstVertex(), bucket.layer(), bucket.textureIndex(), bucket.flags(),
                        bucket.material(), NO_MATERIAL_BUFFER);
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
                           SurfaceMaterial material, long materialAddress) {
        records.putLong(vertexAddress).putLong(previousPositionAddress);
        records.putFloat(x).putFloat(y).putFloat(z).putInt(firstVertex);
        records.putInt(layer.ordinal()).putInt(textureIndex).putInt(flags).putInt(material.ordinal());
        records.putLong(materialAddress).putLong(0);
    }

    @Override
    public void close() {
        for (Slot slot : this.slots) {
            slot.close();
        }
        this.scratch.close();
    }
}
