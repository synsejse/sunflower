package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import com.synsenetwork.sunflower.client.vk.ScratchBuffer;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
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

/** Keeps a compacted BLAS for every section mesh vanilla has on the GPU, built directly from vanilla's vertex buffers. */
public final class SectionBlasManager implements AutoCloseable {
    /** Snapshot of terrain BLAS counts, triangle count, compaction progress, and GPU buffer bytes. */
    public record Stats(
            int blasCount,
            int compactedCount,
            int pendingCompactCount,
            long blasBytes,
            long uncompactedBytes,
            long triangleCount,
            long scratchBytes,
            long indexBytes,
            long materialBytes) {
    }

    /** A mesh vanilla started using, or with {@code geometry == null}, one it released. */
    private record Event(SectionMesh mesh, SectionGeometry geometry) {
    }

    /** A BLAS whose GPU build command has not yet been recorded. */
    private record Build(SectionMesh mesh, SectionBlas blas, long scratchSizeBytes) {
    }

    private final VkContext ctx;
    private final QuadIndexBuffer indices;
    private final ScratchBuffer scratch;
    private final BlasCompactor compactor;
    /** Filled by vanilla's mesh workers as well as the render thread. */
    private final Queue<Event> events = new ConcurrentLinkedQueue<>();
    private final Map<SectionMesh, SectionGeometry> waiting = new IdentityHashMap<>();
    private final Map<SectionMesh, List<SectionBlas>> built = new IdentityHashMap<>();

    public SectionBlasManager(VkContext ctx) {
        this.ctx = ctx;
        this.indices = new QuadIndexBuffer(ctx);
        this.scratch = new ScratchBuffer(ctx);
        this.compactor = new BlasCompactor(ctx);
    }

    /** Records that a section started using a mesh; non-empty meshes arrive under vanilla's upload lock. */
    public void meshSet(SectionRenderDispatcher dispatcher, SectionRenderDispatcher.RenderSection section,
                        SectionMesh mesh, SectionMesh previous) {
        if (!(mesh instanceof CompiledSectionMesh compiled) || !compiled.hasRenderableLayers()) {
            return;
        }

        boolean replacement = previous instanceof CompiledSectionMesh;
        SectionGeometry geometry = SectionGeometry.of(
                this.ctx, dispatcher, compiled, section.getRenderOrigin(), replacement);
        this.events.add(new Event(mesh, geometry));
    }

    public void meshReleased(SectionMesh mesh) {
        // Non-compiled meshes are singletons shared by all empty sections.
        if (!(mesh instanceof CompiledSectionMesh)) {
            return;
        }

        this.events.add(new Event(mesh, null));
    }

    Collection<List<SectionBlas>> sections() {
        return this.built.values();
    }

    // --- Milestone #7 ---
    /** See {@link QuadIndexBuffer#address}. */
    long quadIndexAddress(int quadCount) {
        return this.indices.address(quadCount);
    }
    // --- Milestone #7 end ---

    public Stats stats() {
        int blasCount = 0;
        int compactedCount = 0;
        long blasBytes = 0;
        long uncompactedBytes = 0;
        long triangleCount = 0;
        long materialBytes = 0;

        for (List<SectionBlas> section : this.built.values()) {
            for (SectionBlas blas : section) {
                blasCount++;
                if (blas.compacted()) {
                    compactedCount++;
                }
                blasBytes += blas.structure().sizeBytes;
                uncompactedBytes += blas.uncompactedSizeBytes();
                triangleCount += blas.triangleCount();
                materialBytes += blas.materials() != null ? blas.materials().sizeBytes() : 0;
            }
        }

        return new Stats(blasCount, compactedCount, this.compactor.pendingCount(),
                blasBytes, uncompactedBytes, triangleCount, this.scratch.sizeBytes(), this.indices.sizeBytes(),
                materialBytes);
    }

    /**
     * Catches up with vanilla's meshes and compacts ready BLASes from prior frames. Vanilla only reuses a released
     * mesh's memory after the frame finishes, so remaining vertices stay readable for every build recorded here.
     */
    public void update(VkCommandBuffer cb, Vec3 camera) {
        Event event;
        while ((event = this.events.poll()) != null) {
            this.waiting.remove(event.mesh);
            List<SectionBlas> previous = this.built.remove(event.mesh);
            if (previous != null) {
                previous.forEach(SectionBlas::close);
            }
            if (event.geometry != null) {
                this.waiting.put(event.mesh, event.geometry);
            }
        }

        this.compactor.compactReady(cb, this.built);

        if (this.waiting.isEmpty()) {
            return;
        }

        List<Map.Entry<SectionMesh, SectionGeometry>> order = new ArrayList<>(this.waiting.entrySet());
        order.sort(Comparator.comparing((Map.Entry<SectionMesh, SectionGeometry> e) -> !e.getValue().replacement())
                .thenComparingDouble(e -> e.getValue().origin().distToCenterSqr(camera)));

        List<Build> builds = new ArrayList<>();
        int maxNewSections = Math.max(1, SunflowerConfig.HANDLER.instance().blasBuildsPerFrame);
        int newSections = 0;

        for (var entry : order) {
            SectionGeometry geometry = entry.getValue();
            if (!geometry.replacement() && ++newSections > maxNewSections) {
                break;
            }

            List<SectionBlas> section = new ArrayList<>(3);
            this.prepare(entry.getKey(), geometry, geometry.opaque(), false, false, section, builds);
            // --- Milestone #7 ---
            // Apart from the rest, which can then stay as it is when the wind moves them.
            this.prepare(entry.getKey(), geometry, geometry.waving(), false, true, section, builds);
            // --- Milestone #7 end ---
            this.prepare(entry.getKey(), geometry, geometry.translucent(), true, false, section, builds);
            this.built.put(entry.getKey(), section);
            this.waiting.remove(entry.getKey());
        }

        if (builds.isEmpty()) {
            return;
        }

        this.record(cb, builds);
        this.ctx.memoryBarrier(cb);

        List<BlasCompactor.Entry> compactEntries = new ArrayList<>(builds.size());
        for (Build build : builds) {
            compactEntries.add(new BlasCompactor.Entry(build.mesh, build.blas));
        }
        this.compactor.enqueue(cb, compactEntries);
    }

    private void prepare(SectionMesh mesh, SectionGeometry geometry, List<SectionGeometry.Layer> layers,
                         boolean translucent, boolean waving, List<SectionBlas> section, List<Build> builds) {
        if (layers.isEmpty()) {
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var geometries = VkAccelerationStructureGeometryKHR.calloc(layers.size(), stack);
            IntBuffer triangles = stack.mallocInt(layers.size());
            for (int i = 0; i < layers.size(); i++) {
                this.describeGeometry(geometries.get(i), layers.get(i));
                triangles.put(i, layers.get(i).triangleCount());
            }

            var info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack);
            this.describeBuild(info, geometries);

            var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(this.ctx.vkDevice(),
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, triangles, sizes);

            var structure = new AccelerationStructure(this.ctx, "section BLAS",
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR,
                    sizes.accelerationStructureSize());
            var materials = geometry.materials() != null
                    ? new MaterialBuffer(this.ctx, layers, geometry.materials())
                    : null;
            SectionBlas blas = new SectionBlas(structure, geometry.origin(), layers, translucent, waving, materials);
            section.add(blas);
            builds.add(new Build(mesh, blas, this.ctx.alignScratch(sizes.buildScratchSize())));
        }
    }

    /** Records all builds in one Vulkan call so the driver can schedule them in parallel. */
    private void record(VkCommandBuffer cb, List<Build> builds) {
        long totalScratchBytes = builds.stream().mapToLong(Build::scratchSizeBytes).sum();
        long scratchAddress = this.scratch.address(totalScratchBytes);
        int geometryCount = builds.stream().mapToInt(build -> build.blas.layers().size()).sum();

        // Too large for LWJGL's thread stack.
        PointerBuffer pRanges = MemoryUtil.memAllocPointer(builds.size());
        try (var infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(builds.size());
             var geometries = VkAccelerationStructureGeometryKHR.calloc(geometryCount);
             var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(geometryCount)) {
            int next = 0;
            for (int i = 0; i < builds.size(); i++) {
                SectionBlas blas = builds.get(i).blas;
                int first = next;
                for (SectionGeometry.Layer layer : blas.layers()) {
                    this.describeGeometry(geometries.get(next), layer);
                    ranges.get(next).primitiveCount(layer.triangleCount());
                    next++;
                }

                this.describeBuild(infos.get(i), geometries.slice(first, blas.layers().size()));
                infos.get(i).dstAccelerationStructure(blas.structure().handle);
                infos.get(i).scratchData().deviceAddress(scratchAddress);
                pRanges.put(i, ranges.address(first));
                scratchAddress += builds.get(i).scratchSizeBytes;
            }

            KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cb, infos, pRanges);
        } finally {
            MemoryUtil.memFree(pRanges);
        }
    }

    private void describeBuild(VkAccelerationStructureBuildGeometryInfoKHR info,
                               VkAccelerationStructureGeometryKHR.Buffer geometries) {
        int buildFlags = KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR
                | KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR;
        info.sType$Default()
                .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .flags(buildFlags)
                .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(geometries.remaining())
                .pGeometries(geometries);
    }

    private void describeGeometry(VkAccelerationStructureGeometryKHR geometry, SectionGeometry.Layer layer) {
        geometry.sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(switch (layer.layer()) {
                    case SOLID -> KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR;
                    // Rays add up the layers that they pass, so none of them may count twice.
                    case TRANSLUCENT -> KHRAccelerationStructure.VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR;
                    case CUTOUT -> 0;
                });

        var triangles = geometry.geometry().triangles().sType$Default()
                .vertexFormat(VK12.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(SectionGeometry.VERTEX_BYTES)
                .maxVertex(layer.vertexCount() - 1)
                .indexType(VK12.VK_INDEX_TYPE_UINT32);
        triangles.vertexData().deviceAddress(layer.vertexAddress());
        triangles.indexData().deviceAddress(this.indices.address(layer.quadCount()));
    }

    /** Drops every tracked section when vanilla frees its terrain buffers as a whole. */
    public void clear() {
        this.compactor.clear();
        this.events.clear();
        this.waiting.clear();
        for (List<SectionBlas> section : this.built.values()) {
            section.forEach(SectionBlas::close);
        }
        this.built.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.compactor.close();
        this.indices.close();
        this.scratch.close();
    }
}
