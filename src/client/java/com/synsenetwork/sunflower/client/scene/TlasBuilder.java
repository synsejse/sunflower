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
 * Builds the TLAS of a frame, camera-relative to keep precision far from the world origin, and the records through
 * which terrain.slang finds the vertices of a hit.
 */
public final class TlasBuilder implements AutoCloseable {
    // Instance masks, mirrored in terrain.slang.
    private static final int MASK_OPAQUE = 1;
    private static final int MASK_TRANSLUCENT = 2;

    private static final int INSTANCE_SIZE = 64;
    private static final int RECORD_SIZE = 32;

    /** The copy of one frame in flight, with room for {@code capacity} instances and twice the records. */
    private static final class Slot {
        private int capacity;
        private VkBufferAlloc instances;
        private VkBufferAlloc records;
        private AccelerationStructure structure;

        private void close() {
            if (this.structure != null) {
                this.instances.close();
                this.records.close();
                this.structure.close();
            }
        }
    }

    private final VkContext ctx;
    private final ScratchBuffer scratch;
    private final Slot[] slots = new Slot[VkContext.FRAMES_IN_FLIGHT];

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

    /** The geometry records, indexed by a hit's instance custom index plus geometry index. */
    public VkBufferAlloc records(int frame) {
        return this.slots[frame].records;
    }

    public void build(VkCommandBuffer cb, int frame, SectionBlasManager sections, Vec3 camera) {
        int count = sections.sections().stream().mapToInt(List::size).sum();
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

            if (slot.structure == null || slot.capacity < count) {
                this.grow(slot, info.get(0), Math.max(1024, Integer.highestOneBit(count) * 2));
            }
            this.write(slot, sections, camera);

            geometry.geometry().instances().data().deviceAddress(slot.instances.address);
            info.dstAccelerationStructure(slot.structure.handle);
            long scratchSize = this.sizes(stack, info.get(0), count).buildScratchSize();
            info.scratchData().deviceAddress(this.scratch.address(scratchSize));
            var range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(count);
            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, info, stack.pointers(range));
        }
    }

    private VkAccelerationStructureBuildSizesInfoKHR sizes(
            MemoryStack stack, VkAccelerationStructureBuildGeometryInfoKHR info, int count) {
        var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
        KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, stack.ints(count),
                sizes);
        return sizes;
    }

    private void grow(Slot slot, VkAccelerationStructureBuildGeometryInfoKHR info, int capacity) {
        slot.close();
        slot.capacity = capacity;
        int instanceUsage = VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
                | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        slot.instances = VkBufferAlloc.hostVisible(this.ctx, "TLAS instances", (long) capacity * INSTANCE_SIZE,
                instanceUsage);
        slot.records = VkBufferAlloc.hostVisible(this.ctx, "geometry records", (long) capacity * 2 * RECORD_SIZE,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            slot.structure = new AccelerationStructure(this.ctx, "TLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR,
                    this.sizes(stack, info, capacity).accelerationStructureSize());
        }
    }

    private void write(Slot slot, SectionBlasManager sections, Vec3 camera) {
        ByteBuffer instances = slot.instances.mapped();
        ByteBuffer records = slot.records.mapped();
        int record = 0;
        for (List<SectionBlas> section : sections.sections()) {
            for (SectionBlas blas : section) {
                float x = (float) (blas.origin().getX() - camera.x);
                float y = (float) (blas.origin().getY() - camera.y);
                float z = (float) (blas.origin().getZ() - camera.z);

                // VkAccelerationStructureInstanceKHR. No flags: vanilla's winding already is what Vulkan calls front.
                instances.putFloat(1).putFloat(0).putFloat(0).putFloat(x);
                instances.putFloat(0).putFloat(1).putFloat(0).putFloat(y);
                instances.putFloat(0).putFloat(0).putFloat(1).putFloat(z);
                instances.putInt(record | (blas.translucent() ? MASK_TRANSLUCENT : MASK_OPAQUE) << 24);
                instances.putInt(0);
                instances.putLong(blas.structure().address);

                for (SectionGeometry.Layer layer : blas.layers()) {
                    records.putLong(layer.bufferAddress()).putInt(layer.layer().ordinal()).putInt(0);
                    records.putFloat(x).putFloat(y).putFloat(z).putInt(layer.firstVertex());
                    record++;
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
