package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import com.synsenetwork.sunflower.client.vk.ScratchBuffer;
import com.synsenetwork.sunflower.client.vk.VkBufferAlloc;
import com.synsenetwork.sunflower.client.vk.VkContext;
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
    private static final int MASK_OPAQUE = 1;
    private static final int MASK_TRANSLUCENT = 2;

    private static final int MIN_CAPACITY = 1024;
    private static final int MAX_RECORDS_PER_INSTANCE = 2;
    private static final int INSTANCE_BYTES = 64;
    private static final int RECORD_BYTES = 32;

    /** Snapshot of TLAS instance count and GPU buffer bytes across all in-flight slots. */
    public record Stats(
            int instanceCount,
            long structureBytes,
            long instanceBufferBytes,
            long recordBufferBytes,
            long scratchBytes) {
    }

    /** Per-frame-in-flight buffers holding up to {@code capacity} instances and {@code 2 * capacity} records. */
    private static final class Slot {
        private int capacity;
        private VkBufferAlloc instances;
        private VkBufferAlloc records;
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
            this.capacity = 0;
        }
    }

    private final VkContext ctx;
    private final ScratchBuffer scratch;
    private final Slot[] slots = new Slot[VkContext.FRAMES_IN_FLIGHT];
    private int lastInstanceCount;

    public TlasBuilder(VkContext ctx) {
        this.ctx = ctx;
        this.scratch = new ScratchBuffer(ctx);
        for (int i = 0; i < this.slots.length; i++) {
            this.slots[i] = new Slot();
        }
    }

    /** Valid for this frame after {@link #build}. */
    public long structure(int frame) {
        return this.slots[frame].structure.handle;
    }

    /** Geometry records indexed by a hit's {@code instanceCustomIndex + geometryIndex}. */
    public VkBufferAlloc records(int frame) {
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

    public void build(VkCommandBuffer cb, int frame, SectionBlasManager sections, Vec3 camera) {
        int instanceCount = sections.sections().stream().mapToInt(List::size).sum();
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

            if (slot.structure == null || slot.capacity < instanceCount) {
                this.grow(slot, info.get(0), Math.max(MIN_CAPACITY, Integer.highestOneBit(instanceCount) * 2));
            }
            this.write(slot, sections, camera);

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

    private void grow(Slot slot, VkAccelerationStructureBuildGeometryInfoKHR info, int capacity) {
        slot.close();
        slot.capacity = capacity;

        int instanceUsage = VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        slot.instances = VkBufferAlloc.hostVisible(
                this.ctx, "TLAS instances", (long) capacity * INSTANCE_BYTES, instanceUsage);
        slot.records = VkBufferAlloc.hostVisible(
                this.ctx, "geometry records", (long) capacity * MAX_RECORDS_PER_INSTANCE * RECORD_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            slot.structure = new AccelerationStructure(this.ctx, "TLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR,
                    this.querySizes(stack, info, capacity).accelerationStructureSize());
        }
    }

    private void write(Slot slot, SectionBlasManager sections, Vec3 camera) {
        ByteBuffer instances = slot.instances.mapped();
        ByteBuffer records = slot.records.mapped();
        int recordIndex = 0;

        for (List<SectionBlas> section : sections.sections()) {
            for (SectionBlas blas : section) {
                float x = (float) (blas.origin().getX() - camera.x);
                float y = (float) (blas.origin().getY() - camera.y);
                float z = (float) (blas.origin().getZ() - camera.z);

                // VkAccelerationStructureInstanceKHR. No flags: vanilla's winding already matches Vulkan front-facing.
                instances.putFloat(1).putFloat(0).putFloat(0).putFloat(x);
                instances.putFloat(0).putFloat(1).putFloat(0).putFloat(y);
                instances.putFloat(0).putFloat(0).putFloat(1).putFloat(z);
                instances.putInt(recordIndex | (blas.translucent() ? MASK_TRANSLUCENT : MASK_OPAQUE) << 24);
                instances.putInt(0);
                instances.putLong(blas.structure().address);

                for (SectionGeometry.Layer layer : blas.layers()) {
                    records.putLong(layer.bufferAddress()).putInt(layer.layer().ordinal()).putInt(0);
                    records.putFloat(x).putFloat(y).putFloat(z).putInt(layer.firstVertex());
                    recordIndex++;
                }
            }
        }
    }

    @Override
    public void close() {
        for (Slot slot : this.slots) {
            slot.close();
        }
        this.scratch.close();
    }
}
