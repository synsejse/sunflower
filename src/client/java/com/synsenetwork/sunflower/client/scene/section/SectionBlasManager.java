package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.StagingBuffer;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas.Kind;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.vulkan.acceleration.BlasCompactor;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Keeps a compacted BLAS for every section mesh vanilla has on the GPU, built directly from vanilla's vertex buffers.
 * Tracks their coverage separately so distant terrain can follow arrivals and departures alone.
 */
public final class SectionBlasManager implements AutoCloseable {
    /** Snapshot of terrain BLAS counts, triangle count, compaction progress, and GPU buffer bytes. */
    public record Stats(
            int blasCount,
            int compactedCount,
            int pendingCompactCount,
            int waitingSections,
            long blasBytes,
            long uncompactedBytes,
            long triangleCount,
            long scratchBytes,
            long indexBytes,
            long materialBytes) {
    }

    /**
     * A BLAS and its place in {@link #terrain}. Mutable so that a pending compaction finds the BLAS wherever a removal
     * has moved it, and can swap in the compacted one.
     */
    private static final class Entry implements BlasCompactor.Target {
        /** -1 once the section is gone. */
        private int index;
        private SectionBlas blas;

        private Entry(int index, SectionBlas blas) {
            this.index = index;
            this.blas = blas;
        }

        @Override
        public AccelerationStructure structure() {
            return this.blas.structure();
        }

        @Override
        public boolean isLive() {
            return this.index >= 0;
        }

        @Override
        public void compacted(AccelerationStructure structure) {
            this.blas = this.blas.withCompacted(structure);
        }
    }

    /** What vanilla has done with a section since the last frame. */
    private sealed interface Event {
        record MeshSet(SectionMesh mesh, SectionGeometry geometry) implements Event {
        }

        record MeshReleased(SectionMesh mesh) implements Event {
        }

        /** Its last visible block is gone. */
        record Emptied(long section) implements Event {
        }

        /** It moves on to another place, or away with its world. */
        record Left(long section) implements Event {
        }
    }

    /** A mesh without a BLAS, and the square of its distance from the camera. */
    private record Waiting(SectionMesh mesh, SectionGeometry geometry, double distance) {
    }

    private final SunflowerVulkanContext ctx;
    private final QuadIndexBuffer indices;
    private final BlasCompactor compactor;
    /** Filled by vanilla's mesh workers as well as the render thread. */
    private final Queue<Event> events = new ConcurrentLinkedQueue<>();
    private final Map<SectionMesh, SectionGeometry> waiting = new IdentityHashMap<>();
    private final Map<SectionMesh, List<Entry>> built = new IdentityHashMap<>();
    /**
     * Every BLAS of {@link #built} in one row without gaps, which {@code TlasBuilder} keeps its instances in the order
     * of. Removing one moves the last one into its place, so that all others stay where they are.
     */
    private final List<Entry> terrain = new ArrayList<>();
    private final SectionCoverage coverage = new SectionCoverage();
    private long revision;

    public SectionBlasManager(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.indices = new QuadIndexBuffer(ctx);
        this.compactor = new BlasCompactor(ctx, "section BLAS (compacted)");
    }

    /** The dispatcher owns this buffer, including across world changes. */
    public StagingBuffer createStaging(int maximumBytes) {
        return new TerrainStaging(this.ctx, maximumBytes);
    }

    /** Records that a section started using a mesh; non-empty meshes arrive under vanilla's upload lock. */
    public void meshSet(SectionRenderDispatcher dispatcher, SectionRenderDispatcher.RenderSection section,
                        SectionMesh mesh, SectionMesh previous) {
        if (!(mesh instanceof CompiledSectionMesh compiled) || !compiled.hasRenderableLayers()) {
            if (previous instanceof CompiledSectionMesh before && before.hasRenderableLayers()) {
                this.events.add(new Event.Emptied(section.getSectionNode()));
            }
            return;
        }

        boolean replacement = previous instanceof CompiledSectionMesh;
        SectionGeometry geometry = SectionGeometry.of(
                this.ctx, dispatcher, compiled, section.getRenderOrigin(), replacement);
        this.events.add(new Event.MeshSet(mesh, geometry));
    }

    public void meshReleased(SectionMesh mesh) {
        // Non-compiled meshes are singletons shared by all empty sections.
        if (!(mesh instanceof CompiledSectionMesh)) {
            return;
        }

        this.events.add(new Event.MeshReleased(mesh));
    }

    /** Records that a section which has been compiled leaves its place. */
    public void sectionLeft(long section) {
        this.events.add(new Event.Left(section));
    }

    /** Changes whenever the order of the instances or any of their BLASes does. */
    public long revision() {
        return this.revision;
    }

    public SectionCoverage coverage() {
        return this.coverage;
    }

    public int instanceCount() {
        return this.terrain.size();
    }

    /** The BLAS at a place below {@link #instanceCount}. It stays there until its own section goes. */
    public SectionBlas instance(int index) {
        return this.terrain.get(index).blas;
    }

    public QuadIndexBuffer indices() {
        return this.indices;
    }

    public Stats stats(SectionUpload upload) {
        int compactedCount = 0;
        long blasBytes = 0;
        long uncompactedBytes = 0;
        long triangleCount = 0;
        long materialBytes = 0;

        for (Entry entry : this.terrain) {
            SectionBlas blas = entry.blas;
            if (blas.compacted()) {
                compactedCount++;
            }
            blasBytes += blas.structure().sizeBytes;
            uncompactedBytes += blas.uncompactedSizeBytes();
            triangleCount += blas.triangleCount();
            materialBytes += blas.materials() != null ? blas.materials().sizeBytes() : 0;
        }

        return new Stats(this.terrain.size(), compactedCount, this.compactor.pendingCount(), this.waiting.size(),
                blasBytes, uncompactedBytes, triangleCount, upload.batch.scratchBytes(), this.indices.sizeBytes(),
                materialBytes);
    }

    /**
     * Catches up with vanilla's meshes and compacts ready BLASes from prior frames. Vanilla only reuses a released
     * mesh's memory after the frame finishes, so remaining vertices stay readable for every build recorded here.
     */
    public void update(VkCommandBuffer cb, Vec3 camera, SectionUpload upload) {
        this.coverage.beginFrame();
        Event event;
        while ((event = this.events.poll()) != null) {
            switch (event) {
                case Event.MeshSet(SectionMesh mesh, SectionGeometry geometry) -> {
                    this.forget(mesh);
                    this.waiting.put(mesh, geometry);
                }
                case Event.MeshReleased(SectionMesh mesh) -> this.forget(mesh);
                case Event.Emptied(long section) -> this.coverage.emptied(section);
                case Event.Left(long section) -> this.coverage.left(section);
            }
        }

        if (this.compactor.compactReady(cb)) {
            this.revision++;
        }

        if (this.waiting.isEmpty()) {
            return;
        }

        List<Entry> builds = new ArrayList<>();
        this.prepareSections(this.nextSections(camera), builds, upload);
        if (builds.isEmpty()) {
            return;
        }

        this.revision++;
        this.ctx.profiler.count("terrain BLAS builds", builds.size());
        this.ctx.barriers.copyToBuild(cb);
        upload.batch.record(cb);
        this.ctx.barriers.buildToBuild(cb);
        this.compactor.enqueue(cb, builds);
    }

    private void forget(SectionMesh mesh) {
        this.waiting.remove(mesh);
        List<Entry> previous = this.built.remove(mesh);
        if (previous != null) {
            this.coverage.remove(previous.getFirst().blas.origin());
            previous.forEach(this::remove);
        }
    }

    /**
     * All sections that replace others, whose blocks would be missing for a frame, and of the new ones the nearest.
     * Thousands of those wait while a world loads.
     */
    private List<Waiting> nextSections(Vec3 camera) {
        int maxNewSections = Math.max(1, SunflowerConfig.HANDLER.instance().blasBuildsPerFrame);
        List<Waiting> next = new ArrayList<>();
        PriorityQueue<Waiting> nearest =
                new PriorityQueue<>(Comparator.comparingDouble(Waiting::distance).reversed());
        this.waiting.forEach((mesh, geometry) -> {
            Waiting section = new Waiting(mesh, geometry, geometry.origin().distToCenterSqr(camera));
            if (geometry.replacement()) {
                next.add(section);
                return;
            }

            nearest.add(section);
            if (nearest.size() > maxNewSections) {
                nearest.remove();
            }
        });
        next.addAll(nearest);
        return next;
    }

    private void prepareSections(List<Waiting> next, List<Entry> builds, SectionUpload upload) {
        for (Waiting waiting : next) {
            SectionGeometry geometry = waiting.geometry;
            List<Entry> section = new ArrayList<>(Kind.values().length);
            geometry.layers().forEach((kind, layers) -> {
                SectionBlas blas = this.prepare(geometry, kind, layers, upload);
                SectionBlasManager.Entry added = new Entry(this.terrain.size(), blas);
                this.terrain.add(added);
                section.add(added);
                builds.add(added);
            });
            if (!section.isEmpty()) {
                this.coverage.add(geometry.origin());
                this.built.put(waiting.mesh, section);
            }
            this.waiting.remove(waiting.mesh);
        }
    }

    /** Takes a BLAS out of {@link #terrain}, where the last one gets its place. */
    private void remove(Entry removed) {
        Entry last = this.terrain.removeLast();
        if (last != removed) {
            last.index = removed.index;
            this.terrain.set(last.index, last);
        }

        removed.index = -1;
        removed.blas.close();
        this.revision++;
    }

    private SectionBlas prepare(SectionGeometry geometry, Kind kind, List<SectionGeometry.Layer> layers,
                                SectionUpload upload) {
        SectionMaterials source = geometry.materials();
        GreedyMesh greedy = source != null ? source.greedyMesh(kind) : null;
        List<BlasBatch.Geometry> triangles = new ArrayList<>(layers.size());
        int triangleCount = 0;
        for (SectionGeometry.Layer layer : layers) {
            BlasBatch.Geometry part = greedy != null && GreedyMesh.LAYERS.contains(layer.layer())
                    ? layer.triangles(greedy, upload.indices(greedy))
                    : layer.triangles(this.indices);
            triangles.add(part);
            triangleCount += part.triangleCount();
        }

        BlasBatch.Sizes sizes = upload.batch.measure(triangles);
        AccelerationStructure structure = new AccelerationStructure(this.ctx, "section BLAS",
                KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, sizes.structureBytes());
        upload.batch.build(structure, triangles, sizes);

        SectionMaterialBuffer materials = source != null
                ? new SectionMaterialBuffer(this.ctx, upload, layers, source, greedy)
                : null;
        return new SectionBlas(structure, geometry.origin(), layers, kind, materials, triangleCount);
    }

    /** Drops every tracked section when vanilla frees its terrain buffers as a whole. */
    public void clear() {
        this.compactor.clear();
        this.events.clear();
        this.waiting.clear();
        for (Entry entry : this.terrain) {
            entry.blas.close();
        }
        this.revision++;
        this.terrain.clear();
        this.built.clear();
        this.coverage.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.compactor.close();
        this.indices.close();
    }
}
