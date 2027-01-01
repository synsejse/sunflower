package com.synsenetwork.sunflower.client.gpu.acceleration;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;

import java.nio.ByteBuffer;

/**
 * A TLAS and the instances that it is built from. The CPU writes those into a buffer that the GPU reads, where each
 * stays until it is written again.
 */
public final class InstancedStructure implements AutoCloseable {
    /** Of {@code VkAccelerationStructureInstanceKHR}: three rows of four floats, two words and an address. */
    private static final int INSTANCE_BYTES = 64;
    private static final int POSITION_X = 12;
    private static final int POSITION_Y = 28;
    private static final int POSITION_Z = 44;
    /** The mask and the flags are in the top bytes of words that begin with a number. */
    private static final int TOP_BYTE = 24;

    public final int capacity;
    public final AccelerationStructure structure;
    private final SunflowerBuffer buffer;
    private final ByteBuffer instances;
    private final long scratchBytes;

    /** @param capacity how many instances there can be */
    public InstancedStructure(Gpu gpu, int capacity) {
        this.capacity = capacity;
        this.buffer = SunflowerBuffer.hostVisible(
                gpu, "TLAS instances", (long) capacity * INSTANCE_BYTES, BufferUse.BUILD_INPUT);
        this.instances = this.buffer.mapped();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                    .sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(gpu.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                    this.describe(stack, 0).get(0), stack.ints(capacity), sizes);
            this.structure = AccelerationStructure.ofInstances(gpu, "TLAS", sizes.accelerationStructureSize());
            this.scratchBytes = sizes.buildScratchSize();
        }
    }

    /**
     * Puts a BLAS into the scene without turning or scaling it.
     *
     * @param customIndex what shaders get to know of a hit, in 24 bits
     * @param mask        8 bits, of which a ray has to share one to see it
     * @param twoSided    whether rays that skip the backs of triangles see them here
     */
    public void write(int index, float x, float y, float z, int customIndex, int mask, boolean twoSided,
                      AccelerationStructure triangles) {
        int flags = twoSided ? KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR : 0;
        this.instances.position(index * INSTANCE_BYTES)
                .putFloat(1).putFloat(0).putFloat(0).putFloat(x)
                .putFloat(0).putFloat(1).putFloat(0).putFloat(y)
                .putFloat(0).putFloat(0).putFloat(1).putFloat(z)
                .putInt(customIndex | mask << TOP_BYTE)
                .putInt(flags << TOP_BYTE)
                .putLong(triangles.address);
    }

    /** Only changes the place of an instance that was written before. */
    public void move(int index, float x, float y, float z) {
        int start = index * INSTANCE_BYTES;
        this.instances.putFloat(start + POSITION_X, x)
                .putFloat(start + POSITION_Y, y)
                .putFloat(start + POSITION_Z, z);
    }

    /**
     * Records the build from {@code count} instances that lie next to each other. The caller orders it after the builds
     * of their BLASes and after the last one with the same scratch memory.
     */
    public void build(GpuCommands commands, AccelerationScratchBuffer scratch, int first, int count) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer info =
                    this.describe(stack, this.buffer.address + (long) first * INSTANCE_BYTES);
            info.dstAccelerationStructure(this.structure.handle);
            info.scratchData().deviceAddress(scratch.address(this.scratchBytes));

            VkAccelerationStructureBuildRangeInfoKHR.Buffer range =
                    VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(count);
            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(commands.buffer, info, stack.pointers(range));
        }
    }

    private VkAccelerationStructureBuildGeometryInfoKHR.Buffer describe(MemoryStack stack, long instancesAddress) {
        VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack)
                .sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR);
        geometry.geometry().instances().sType$Default().data().deviceAddress(instancesAddress);

        return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack)
                .sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
                .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(1)
                .pGeometries(geometry);
    }

    @Override
    public void close() {
        this.buffer.close();
        this.structure.close();
    }
}
