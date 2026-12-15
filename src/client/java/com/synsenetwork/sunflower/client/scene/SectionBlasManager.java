package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import com.synsenetwork.sunflower.client.vk.ScratchBuffer;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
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

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Keeps a BLAS for every section mesh vanilla has on the GPU, built straight from vanilla's vertex buffers. */
public final class SectionBlasManager implements AutoCloseable {
    /** New sections may arrive by the hundred; building them over some frames avoids a hitch. */
    private static final int NEW_SECTIONS_PER_FRAME = 64;

    /** A mesh vanilla started to use, or with no geometry, one it released. */
    private record Event(SectionMesh mesh, SectionGeometry geometry) {
    }

    private final VkContext ctx;
    private final QuadIndexBuffer indices;
    private final ScratchBuffer scratch;
    /** Filled by vanilla's mesh workers as well as the render thread. */
    private final Queue<Event> events = new ConcurrentLinkedQueue<>();
    private final Map<SectionMesh, SectionGeometry> waiting = new IdentityHashMap<>();
    private final Map<SectionMesh, List<SectionBlas>> built = new IdentityHashMap<>();

    public SectionBlasManager(VkContext ctx) {
        this.ctx = ctx;
        this.indices = new QuadIndexBuffer(ctx);
        this.scratch = new ScratchBuffer(ctx);
    }

    /** A section starts to use a mesh. Those with geometry come from vanilla's upload, which holds its lock. */
    public void meshSet(SectionRenderDispatcher dispatcher, SectionRenderDispatcher.RenderSection section,
                        SectionMesh mesh, SectionMesh previous) {
        if (mesh instanceof CompiledSectionMesh compiled && compiled.hasRenderableLayers()) {
            boolean replacement = previous instanceof CompiledSectionMesh;
            this.events.add(new Event(mesh,
                    SectionGeometry.of(this.ctx, dispatcher, mesh, section.getRenderOrigin(), replacement)));
        }
    }

    public void meshReleased(SectionMesh mesh) {
        // The other kinds are constants shared by all empty sections.
        if (mesh instanceof CompiledSectionMesh) {
            this.events.add(new Event(mesh, null));
        }
    }

    Collection<List<SectionBlas>> sections() {
        return this.built.values();
    }

    /**
     * Catches up with vanilla's meshes. Vanilla reuses the memory of a released mesh only at the end of a frame, so
     * vertices of everything that is left stay readable for the frame being recorded.
     */
    public void update(VkCommandBuffer cb, Vec3 camera) {
        Event event;
        while ((event = this.events.poll()) != null) {
            this.waiting.remove(event.mesh);
            closeAll(this.built.remove(event.mesh));
            if (event.geometry != null) {
                this.waiting.put(event.mesh, event.geometry);
            }
        }
        if (this.waiting.isEmpty()) {
            return;
        }

        List<Map.Entry<SectionMesh, SectionGeometry>> order = new ArrayList<>(this.waiting.entrySet());
        order.sort(Comparator.comparing((Map.Entry<SectionMesh, SectionGeometry> e) -> !e.getValue().replacement())
                .thenComparingDouble(e -> e.getValue().origin().distToCenterSqr(camera)));
        List<Build> builds = new ArrayList<>();
        int newSections = 0;
        for (var entry : order) {
            SectionGeometry geometry = entry.getValue();
            if (!geometry.replacement() && ++newSections > NEW_SECTIONS_PER_FRAME) {
                break;
            }
            List<SectionBlas> section = new ArrayList<>(2);
            this.prepare(geometry.origin(), geometry.opaque(), false, section, builds);
            this.prepare(geometry.origin(), geometry.translucent(), true, section, builds);
            this.built.put(entry.getKey(), section);
            this.waiting.remove(entry.getKey());
        }
        this.record(cb, builds);
    }

    /** A BLAS whose build is still to be recorded. */
    private record Build(SectionBlas blas, long scratchSize) {
    }

    private void prepare(BlockPos origin, List<SectionGeometry.Layer> layers, boolean translucent,
                         List<SectionBlas> section, List<Build> builds) {
        if (layers.isEmpty()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var geometries = VkAccelerationStructureGeometryKHR.calloc(layers.size(), stack);
            IntBuffer triangles = stack.mallocInt(layers.size());
            for (int i = 0; i < layers.size(); i++) {
                this.describe(geometries.get(i), layers.get(i));
                triangles.put(i, layers.get(i).triangleCount());
            }
            var info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack);
            describe(info, geometries);
            var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, triangles, sizes);

            var structure = new AccelerationStructure(this.ctx, "section BLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR,
                    sizes.accelerationStructureSize());
            SectionBlas blas = new SectionBlas(structure, origin, layers, translucent);
            section.add(blas);
            builds.add(new Build(blas, VkContext.alignUp(sizes.buildScratchSize(), this.ctx.scratchAlignment())));
        }
    }

    /** Records all builds as one command, which lets the driver run them in parallel. */
    private void record(VkCommandBuffer cb, List<Build> builds) {
        if (builds.isEmpty()) {
            return;
        }
        long scratchAddress = this.scratch.address(builds.stream().mapToLong(Build::scratchSize).sum());
        int geometryCount = builds.stream().mapToInt(build -> build.blas.layers().size()).sum();

        // Too much for LWJGL's thread stack.
        PointerBuffer pRanges = MemoryUtil.memAllocPointer(builds.size());
        try (var infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(builds.size());
             var geometries = VkAccelerationStructureGeometryKHR.calloc(geometryCount);
             var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(geometryCount)) {
            int next = 0;
            for (int i = 0; i < builds.size(); i++) {
                SectionBlas blas = builds.get(i).blas;
                int first = next;
                for (SectionGeometry.Layer layer : blas.layers()) {
                    this.describe(geometries.get(next), layer);
                    ranges.get(next).primitiveCount(layer.triangleCount());
                    next++;
                }
                describe(infos.get(i), geometries.slice(first, blas.layers().size()));
                infos.get(i).dstAccelerationStructure(blas.structure().handle);
                infos.get(i).scratchData().deviceAddress(scratchAddress);
                pRanges.put(i, ranges.address(first));
                scratchAddress += builds.get(i).scratchSize;
            }
            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, infos, pRanges);
        } finally {
            MemoryUtil.memFree(pRanges);
        }
    }

    private static void describe(VkAccelerationStructureBuildGeometryInfoKHR info,
                                 VkAccelerationStructureGeometryKHR.Buffer geometries) {
        info.sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(geometries.remaining())
                .pGeometries(geometries);
    }

    private void describe(VkAccelerationStructureGeometryKHR geometry, SectionGeometry.Layer layer) {
        geometry.sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(layer.layer() == ChunkSectionLayer.SOLID
                        ? KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR : 0);
        var triangles = geometry.geometry().triangles().sType$Default()
                .vertexFormat(VK12.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(SectionGeometry.VERTEX_SIZE)
                .maxVertex(layer.vertexCount() - 1)
                .indexType(VK12.VK_INDEX_TYPE_UINT32);
        triangles.vertexData().deviceAddress(layer.vertexAddress());
        triangles.indexData().deviceAddress(this.indices.address(layer.quadCount()));
    }

    private static void closeAll(List<SectionBlas> section) {
        if (section != null) {
            section.forEach(blas -> blas.structure().close());
        }
    }

    /** Forgets every section, for when vanilla frees the terrain buffers as a whole. */
    public void clear() {
        this.events.clear();
        this.waiting.clear();
        this.built.values().forEach(SectionBlasManager::closeAll);
        this.built.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.indices.close();
        this.scratch.close();
    }
}
