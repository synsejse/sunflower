package com.synsenetwork.sunflower.client.vulkan.acceleration;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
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
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects one frame's BLAS builds of one kind to record them in a single call, so the GPU can run them side by side.
 */
public final class BlasBatch implements AutoCloseable {
    /**
     * Triangles that start with a float3 position.
     *
     * @param layer        decides whether rays have to look at the texture
     * @param indexAddress 16- or 32-bit indices, or 0 for a triangle list
     * @param indexType    {@code VK_INDEX_TYPE_UINT16} or {@code UINT32} for those, {@code VK_INDEX_TYPE_NONE_KHR}
     *                     for a triangle list
     */
    public record Geometry(ChunkSectionLayer layer, long vertexAddress, int vertexCount, int triangleCount,
                           long indexAddress, int indexType) {
    }

    /** What a BLAS needs at most. The scratch sizes are aligned. */
    public record Sizes(long structureBytes, long buildScratchBytes, long updateScratchBytes) {
    }

    private record Build(AccelerationStructure structure, List<Geometry> geometries, long scratchBytes,
                         boolean refits) {
    }

    private final SunflowerVulkanContext ctx;
    private final int buildFlags;
    private final int vertexStrideBytes;
    private final AccelerationScratchBuffer scratch;
    private final List<Build> builds = new ArrayList<>();

    /** @param buildFlags {@code VK_BUILD_ACCELERATION_STRUCTURE_*}, the same for all builds */
    public BlasBatch(SunflowerVulkanContext ctx, int buildFlags, int vertexStrideBytes) {
        this.ctx = ctx;
        this.buildFlags = buildFlags;
        this.vertexStrideBytes = vertexStrideBytes;
        this.scratch = new AccelerationScratchBuffer(ctx);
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
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, triangles, sizes);
            return new Sizes(sizes.accelerationStructureSize(), this.ctx.alignScratch(sizes.buildScratchSize()),
                    this.ctx.alignScratch(sizes.updateScratchSize()));
        }
    }

    public void build(AccelerationStructure structure, List<Geometry> geometries, Sizes sizes) {
        this.builds.add(new Build(structure, geometries, sizes.buildScratchBytes, false));
    }

    /** Only moves the vertices of a structure that was built from geometries like these, with {@code ALLOW_UPDATE}. */
    public void refit(AccelerationStructure structure, List<Geometry> geometries, Sizes sizes) {
        this.builds.add(new Build(structure, geometries, sizes.updateScratchBytes, true));
    }

    /** Records all builds since the last call. The caller places the barriers before and after them. */
    public void record(VkCommandBuffer cb) {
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

            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, infos, pRanges);
        } finally {
            MemoryUtil.memFree(pRanges);
        }
        this.builds.clear();
    }

    private void describe(VkAccelerationStructureBuildGeometryInfoKHR info,
                          VkAccelerationStructureGeometryKHR.Buffer descriptions, boolean refits) {
        info.sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(this.buildFlags)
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
                    // Rays add up the layers that they pass, so none of them may count twice.
                    case TRANSLUCENT -> KHRAccelerationStructure.VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR;
                    case CUTOUT -> 0;
                });

        VkAccelerationStructureGeometryTrianglesDataKHR triangles = description.geometry().triangles().sType$Default()
                .vertexFormat(VK12.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(this.vertexStrideBytes)
                .maxVertex(geometry.vertexCount - 1)
                .indexType(geometry.indexType);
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
