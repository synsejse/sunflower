package com.synsenetwork.sunflower.client.gpu.acceleration;

import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryTrianglesDataKHR;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects one frame's BLAS builds of one kind to record them in a single call, so the GPU can run them side by side.
 */
public final class BlasBatch implements AutoCloseable {
    /** What becomes of the structures of a batch, which decides how the GPU builds them. */
    public enum Purpose {
        /** They stay, and a {@link BlasCompactor} can make them smaller. */
        STILL(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR),
        /** They stay, and {@link #refit} moves their vertices. */
        MOVING(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_UPDATE_BIT_KHR),
        /** They are built anew every frame. */
        ONE_FRAME(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR);

        private final int flags;

        Purpose(int flags) {
            this.flags = flags;
        }
    }

    /** How a geometry names the corners of its triangles. */
    public enum Indices {
        /** Every three vertices are a triangle. */
        NONE(KHRAccelerationStructure.VK_INDEX_TYPE_NONE_KHR),
        SHORT(VK12.VK_INDEX_TYPE_UINT16),
        INT(VK12.VK_INDEX_TYPE_UINT32);

        private final int vulkan;

        Indices(int vulkan) {
            this.vulkan = vulkan;
        }
    }

    /**
     * Triangles whose vertices start with a {@code float3} position.
     *
     * @param layer        decides whether rays have to look at the texture
     * @param indexAddress 0 with {@link Indices#NONE}
     */
    public record Geometry(ChunkSectionLayer layer, long vertexAddress, int vertexCount, int triangleCount,
                           long indexAddress, Indices indices) {
    }

    /** What a BLAS needs at most. The scratch sizes are aligned. */
    public record Sizes(long structureBytes, long buildScratchBytes, long updateScratchBytes) {
    }

    private record Build(AccelerationStructure structure, List<Geometry> geometries, long scratchBytes,
                         boolean refits) {
    }

    private final Gpu gpu;
    private final Purpose purpose;
    private final int vertexStrideBytes;
    private final AccelerationScratchBuffer scratch;
    private final List<Build> builds = new ArrayList<>();

    public BlasBatch(Gpu gpu, Purpose purpose, int vertexStrideBytes) {
        this.gpu = gpu;
        this.purpose = purpose;
        this.vertexStrideBytes = vertexStrideBytes;
        this.scratch = new AccelerationScratchBuffer(gpu);
    }

    public Sizes measure(List<Geometry> geometries) {
        try (MemoryStack stack = MemoryStack.stackPush();
             VkAccelerationStructureGeometryKHR.Buffer descriptions =
                     VkAccelerationStructureGeometryKHR.calloc(geometries.size())) {
            IntBuffer triangles = stack.mallocInt(geometries.size());
            for (int i = 0; i < geometries.size(); i++) {
                this.describe(descriptions.get(i), geometries.get(i));
                triangles.put(i, geometries.get(i).triangleCount);
            }

            VkAccelerationStructureBuildGeometryInfoKHR info =
                    VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack);
            this.describe(info, descriptions, false);
            VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                    .sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.gpu.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, triangles, sizes);
            return new Sizes(sizes.accelerationStructureSize(), this.gpu.alignScratch(sizes.buildScratchSize()),
                    this.gpu.alignScratch(sizes.updateScratchSize()));
        }
    }

    public void build(AccelerationStructure structure, List<Geometry> geometries, Sizes sizes) {
        this.builds.add(new Build(structure, geometries, sizes.buildScratchBytes, false));
    }

    /** Only moves the vertices of a structure that was built from geometries like these, for {@link Purpose#MOVING}. */
    public void refit(AccelerationStructure structure, List<Geometry> geometries, Sizes sizes) {
        this.builds.add(new Build(structure, geometries, sizes.updateScratchBytes, true));
    }

    /** Records all builds since the last call. The caller places the barriers before and after them. */
    public void record(GpuCommands commands) {
        if (this.builds.isEmpty()) {
            return;
        }

        long scratchAddress = this.scratch.address(this.builds.stream().mapToLong(Build::scratchBytes).sum());
        int geometryCount = this.builds.stream().mapToInt(build -> build.geometries.size()).sum();

        // Too large for LWJGL's thread stack.
        PointerBuffer pRanges = MemoryUtil.memAllocPointer(this.builds.size());
        try (VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos =
                     VkAccelerationStructureBuildGeometryInfoKHR.calloc(this.builds.size());
             VkAccelerationStructureGeometryKHR.Buffer descriptions =
                     VkAccelerationStructureGeometryKHR.calloc(geometryCount);
             VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges =
                     VkAccelerationStructureBuildRangeInfoKHR.calloc(geometryCount)) {
            int next = 0;
            for (int i = 0; i < this.builds.size(); i++) {
                Build build = this.builds.get(i);
                int first = next;
                for (Geometry geometry : build.geometries) {
                    this.describe(descriptions.get(next), geometry);
                    ranges.get(next).primitiveCount(geometry.triangleCount);
                    next++;
                }

                VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(i);
                this.describe(info, descriptions.slice(first, next - first), build.refits);
                info.srcAccelerationStructure(build.refits ? build.structure.handle : VK12.VK_NULL_HANDLE)
                        .dstAccelerationStructure(build.structure.handle)
                        .scratchData().deviceAddress(scratchAddress);
                pRanges.put(i, ranges.address(first));
                scratchAddress += build.scratchBytes;
            }

            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(commands.buffer, infos, pRanges);
        } finally {
            MemoryUtil.memFree(pRanges);
        }
        this.builds.clear();
    }

    private void describe(VkAccelerationStructureBuildGeometryInfoKHR info,
                          VkAccelerationStructureGeometryKHR.Buffer descriptions, boolean refits) {
        info.sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(this.purpose.flags)
                .mode(refits
                        ? KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_UPDATE_KHR
                        : KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(descriptions.remaining())
                .pGeometries(descriptions);
    }

    private void describe(VkAccelerationStructureGeometryKHR description, Geometry geometry) {
        description.sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(switch (geometry.layer) {
                    case SOLID -> KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR;
                    // Tints and cutout coverage count each layer the ray passes exactly once.
                    case TRANSLUCENT, CUTOUT ->
                            KHRAccelerationStructure.VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR;
                });

        VkAccelerationStructureGeometryTrianglesDataKHR triangles = description.geometry().triangles().sType$Default()
                .vertexFormat(VK12.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(this.vertexStrideBytes)
                .maxVertex(geometry.vertexCount - 1)
                .indexType(geometry.indices.vulkan);
        triangles.vertexData().deviceAddress(geometry.vertexAddress);
        triangles.indexData().deviceAddress(geometry.indexAddress);
    }

    public long scratchBytes() {
        return this.scratch.sizeBytes();
    }

    /** Forgets builds that haven't been recorded, whose structures are about to be closed. */
    public void clear() {
        this.builds.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.scratch.close();
    }
}
