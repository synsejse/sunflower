package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import com.synsenetwork.sunflower.client.scene.section.SectionCoverage;
import com.synsenetwork.sunflower.client.scene.section.SectionUpload;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The tiles within reach of the camera in one world: which to read from Voxy, nearest first, which to build meshes
 * for, and which meshes stand in for full-detail sections that aren't in this frame's TLAS. Dropping a tile detaches
 * its pending read and mesh, so that they never reach the TLAS. The mesh worker makes the contents of the meshes,
 * and the render thread uploads and builds them. Once every tile is read and built, frames skip all of this until a
 * read or a mesh finishes, a retry is due, or the camera's chunk, the full-detail coverage or the models change.
 * The worker splits tiles ahead of full detail so their section BLASes can be built over several frames.
 */
final class DistantTiles implements AutoCloseable {
    /** Start splitting one chunk ahead of vanilla so the worker and several frames of builds have time. */
    private static final int SPLIT_AHEAD_CHUNKS = 1;
    /** Voxel columns in a tile of single blocks. Coarser ones have fewer and are read and meshed that much faster. */
    private static final int FULL_COLUMNS = DistantTile.SIZE * DistantTile.SIZE;
    private static final int MAX_PENDING_READ_COLUMNS = 32 * FULL_COLUMNS;
    /** Of tiles that are being meshed on the mesh worker or wait for the build budget with their contents. */
    private static final int MAX_PENDING_MESH_COLUMNS = 16 * FULL_COLUMNS;
    private static final long RETRY_NS = TimeUnit.SECONDS.toNanos(5);

    /**
     * One replacement in progress. Only the render thread touches the meshes built so far. The current tile stays
     * visible until all of them can take its place together.
     */
    private static final class Meshing {
        private final DistantSurface surface;
        private final boolean split;
        private final CompletableFuture<DistantMesher.Result> result;
        private final List<DistantMesh> built = new ArrayList<>();

        private Meshing(Entry entry, CompletableFuture<DistantMesher.Result> result) {
            this.surface = entry.surface;
            this.split = entry.needsSplit();
            this.result = result;
        }
    }

    private static final class Entry {
        private final DistantTile tile;
        /** From the tile's centre to the centre of the camera's tile, in blocks. */
        private int distance;
        /** Index in the current nearest-first order. */
        private int index;
        private DistantTile.Sampling sampling;
        /** Number of full-detail section positions in the tile this frame. */
        private int covered;
        /** In vanilla's view square or the strip just beyond it. */
        private boolean near;
        private @Nullable CompletableFuture<DistantSurface> reading;
        /** Made on the mesh worker, or made and waiting for the build budget. */
        private @Nullable Meshing meshing;
        /** Read by the Voxy worker, which skips the reads of tiles that went out of reach meanwhile. */
        private volatile boolean dropped;
        /** The latest read, or null where Voxy has nothing. */
        private @Nullable DistantSurface surface;
        /** What {@link #meshes} were built from. */
        private @Nullable DistantSurface meshed;
        private List<DistantMesh> meshes = List.of();
        /** Whether {@link #meshes} are per section. */
        private boolean split;
        /** {@code System.nanoTime()} of the next read, {@code Long.MAX_VALUE} until something changes. */
        private long nextRead;

        private Entry(DistantTile tile) {
            this.tile = tile;
        }

        /** Voxels along both sides of the tile. */
        private int columns() {
            int width = DistantTile.SIZE / this.sampling.step();
            return width * width;
        }

        private boolean needsSplit() {
            return this.near || this.covered > 0;
        }

        private void replace(LongSet retained) {
            for (DistantMesh mesh : this.meshes) {
                if (mesh.section() != null && retained.contains(mesh.section().asLong())) {
                    this.meshing.built.add(mesh);
                } else {
                    mesh.close();
                }
            }

            this.meshes = this.meshing.built;
            this.meshed = this.meshing.surface;
            this.split = this.meshing.split;
            this.meshing = null;
        }

        private void release() {
            this.meshes.forEach(DistantMesh::close);
            this.meshes = List.of();
            this.meshed = null;
        }

        private void stopMeshing() {
            if (this.meshing != null) {
                this.meshing.result.cancel(false);
                this.meshing.built.forEach(DistantMesh::close);
                this.meshing = null;
            }
        }

        private void reset() {
            if (this.reading != null) {
                this.reading.cancel(false);
                this.reading = null;
            }
            this.stopMeshing();
            this.release();
            this.surface = null;
            this.nextRead = 0;
        }

        private void drop() {
            this.dropped = true;
            this.reset();
        }
    }

    private final VoxyWorld world;
    private final ExecutorService worker;
    private final ExecutorService meshWorker;
    private final DistantMeshBuffers buffers = new DistantMeshBuffers();
    /** Only ever used on the mesh worker. */
    private final DistantMesher workerMesher = new DistantMesher(this.buffers);
    /** For the tiles that are split at once on the render thread. */
    private final DistantMesher mesher = new DistantMesher(this.buffers);
    private final DistantMeshBuilder builder;
    private final MaterialClassifier classifier;
    private final FoliageClassifier foliage;
    private DistantMaterials materials;
    private final Long2ObjectOpenHashMap<Entry> tiles = new Long2ObjectOpenHashMap<>();
    private final List<Entry> order = new ArrayList<>();
    /** Only tiles with faces need visiting between reads, even at the largest radius. */
    private final List<Entry> populated = new ArrayList<>();
    private boolean populationChanged;
    private boolean resetCoverage;
    private @Nullable ChunkPos cameraChunk;
    private int vanillaChunks;
    /** First entry that might need a read. Changes behind it rewind it. */
    private int nextReadIndex;
    /** Earliest retry in System.nanoTime(), 0 while work remains and Long.MAX_VALUE when settled. */
    private long nextUpdate;
    /** Entries with a pending read, also polled while the other tiles stand. */
    private final List<Entry> pending = new ArrayList<>();
    /** Entries whose meshes are being made, also polled while the other tiles stand. */
    private final List<Entry> pendingMeshes = new ArrayList<>();
    /** Geometry records of {@link #visible}, see {@link #recordCount}. */
    private int records;
    private List<DistantMesh> visible = new ArrayList<>();
    private List<DistantMesh> previouslyVisible = new ArrayList<>();
    private @Nullable DistantTile center;
    private @Nullable DistantRange range;
    /** Distance of the farthest tile with a visible mesh, in blocks. */
    private int farthest;
    private @Nullable String problem;

    DistantTiles(VoxyWorld world, ExecutorService worker, ExecutorService meshWorker, DistantMeshBuilder builder,
                 MaterialClassifier classifier, FoliageClassifier foliage) {
        this.world = world;
        this.worker = worker;
        this.meshWorker = meshWorker;
        this.builder = builder;
        this.classifier = classifier;
        this.foliage = foliage;
        this.materials = new DistantMaterials(classifier, foliage);
    }

    /** Valid until the next update. */
    List<DistantMesh> meshes() {
        return this.visible;
    }

    /** Includes meshes hidden by full-detail sections and replacements still being built. */
    long meshBytes() {
        long bytes = 0;
        for (Entry entry : this.populated) {
            for (int i = 0; i < entry.meshes.size(); i++) {
                bytes += entry.meshes.get(i).sizeBytes();
            }
            if (entry.meshing != null) {
                for (DistantMesh mesh : entry.meshing.built) {
                    bytes += mesh.sizeBytes();
                }
            }
        }
        return bytes;
    }

    /** Geometry records of the visible meshes, one per layer. */
    int recordCount() {
        return this.records;
    }

    /** How far the meshes reach in blocks, 0 while there are none. */
    int reachBlocks() {
        return this.range == null ? 0 : Math.min(this.farthest, this.range.radius);
    }

    /** Why the last read failed, or null. */
    @Nullable String problem() {
        return this.problem;
    }

    /** @param radius and {@code detail} as in {@link DistantRange} */
    void beginFrame(Vec3 camera, int radius, int detail, int vanillaChunks) {
        // Following the camera tile by tile keeps the voxel widths from changing at every step.
        DistantTile center = DistantTile.containing(Mth.floor(camera.x), Mth.floor(camera.z));
        if (this.range == null || !this.range.is(radius, detail)) {
            this.range = new DistantRange(radius, detail);
            this.orderTiles(center);
        } else if (!center.equals(this.center)) {
            this.orderTiles(center);
        }

        ChunkPos chunk = new ChunkPos(Mth.floor(camera.x) >> 4, Mth.floor(camera.z) >> 4);
        if (!this.resetCoverage && chunk.equals(this.cameraChunk) && vanillaChunks == this.vanillaChunks) {
            return;
        }

        this.cameraChunk = chunk;
        this.vanillaChunks = vanillaChunks;
        int reach = vanillaChunks + SPLIT_AHEAD_CHUNKS;
        int last = (DistantTile.SIZE >> 4) - 1;
        for (Entry entry : this.order) {
            int dx = (entry.tile.x() >> 4) - chunk.x();
            int dz = (entry.tile.z() >> 4) - chunk.z();
            entry.near = dx <= reach && dx + last >= -reach && dz <= reach && dz + last >= -reach;
        }
        this.nextUpdate = 0;
    }

    private void orderTiles(DistantTile center) {
        this.center = center;
        this.resetCoverage = true;
        this.populationChanged = true;
        this.nextReadIndex = 0;
        for (Entry entry : this.order) {
            entry.index = -1;
        }
        this.order.clear();
        for (DistantRange.Offset offset : this.range.offsets) {
            int x = center.x() + offset.x();
            int z = center.z() + offset.z();
            long key = DistantTile.key(x, z);
            Entry entry = this.tiles.get(key);
            if (entry == null) {
                entry = new Entry(new DistantTile(x, z));
                this.tiles.put(key, entry);
            }
            entry.index = this.order.size();
            this.order.add(entry);
            entry.distance = offset.distance();
            if (!offset.sampling().equals(entry.sampling)) {
                entry.sampling = offset.sampling();
                entry.nextRead = 0;
            }
        }

        this.tiles.values().removeIf(entry -> {
            if (entry.index >= 0) {
                return false;
            }
            entry.drop();
            return true;
        });
        this.pending.removeIf(entry -> entry.dropped);
        this.pendingMeshes.removeIf(entry -> entry.dropped);
    }

    /**
     * After vanilla's section builds. Takes finished reads and meshes, builds meshes, starts new reads and picks this
     * frame's meshes. Returns whether they differ from the last frame's.
     */
    boolean update(SectionBlasManager sections, SectionUpload upload) {
        // New models may also change which blocks are drawn and how, which the next reads measure again.
        if (!this.materials.isCurrent()) {
            this.nextUpdate = 0;
            this.materials = new DistantMaterials(this.classifier, this.foliage);
            this.nextReadIndex = 0;
            this.populationChanged = true;
            this.order.forEach(Entry::reset);
            this.pending.clear();
            this.pendingMeshes.clear();
        }

        SectionCoverage coverage = sections.coverage();
        boolean pick = this.resetCoverage || !coverage.changed().isEmpty();
        if (pick) {
            this.updateCoverage(coverage);
            this.nextUpdate = 0;
        }
        this.world.drainChanges(this::reread);

        long now = System.nanoTime();
        this.collectReads(now);
        this.collectMeshes();
        if (now < this.nextUpdate) {
            return false;
        }
        this.nextUpdate = Long.MAX_VALUE;
        if (this.populationChanged) {
            this.populated.clear();
            for (Entry entry : this.order) {
                if (entry.surface != null) {
                    this.populated.add(entry);
                }
            }
            this.populationChanged = false;
            pick = true;
        }

        pick |= this.buildMeshes(sections, upload);
        this.startReads(now);
        return pick && this.pickVisible(coverage.positions());
    }

    /** A coarse section spans several tiles. Only the tiles using its voxel width read it or its border. */
    private void reread(VoxyWorld.Change change) {
        DistantTile first = DistantTile.containing(change.x() - 1, change.z() - 1);
        int endX = change.x() + change.span();
        int endZ = change.z() + change.span();
        for (int x = first.x(); x <= endX; x += DistantTile.SIZE) {
            for (int z = first.z(); z <= endZ; z += DistantTile.SIZE) {
                Entry entry = this.tiles.get(DistantTile.key(x, z));
                if (entry != null && change.affects(entry.tile, entry.sampling)) {
                    this.nextUpdate = 0;
                    this.nextReadIndex = Math.min(this.nextReadIndex, entry.index);
                    entry.nextRead = 0;
                }
            }
        }
    }

    /** A cave can't stand in for the hill above it. Count distinct section positions, across all BLAS kinds. */
    private void updateCoverage(SectionCoverage coverage) {
        LongSet positions = coverage.changed();
        if (this.resetCoverage) {
            for (Entry entry : this.order) {
                entry.covered = 0;
            }
            positions = coverage.positions();
        }

        for (LongIterator iterator = positions.iterator(); iterator.hasNext();) {
            long pos = iterator.nextLong();
            Entry entry = this.tiles.get(DistantTile.key(SectionPos.x(pos) << 4, SectionPos.z(pos) << 4));
            if (entry != null) {
                entry.covered += this.resetCoverage || coverage.positions().contains(pos) ? 1 : -1;
            }
        }
        this.resetCoverage = false;
    }

    /** Keeps the surface that the meshes were built from when a read finds the same faces again. */
    private void collectReads(long now) {
        for (int i = this.pending.size() - 1; i >= 0; i--) {
            Entry entry = this.pending.get(i);
            if (!entry.reading.isDone()) {
                continue;
            }

            this.pending.remove(i);
            this.nextUpdate = 0;
            try {
                DistantSurface surface = entry.reading.join();
                if (surface.isEmpty() && entry.surface != null) {
                    this.populationChanged = true;
                    entry.stopMeshing();
                    entry.release();
                    entry.surface = null;
                } else if (!surface.isEmpty() && entry.surface != surface) {
                    this.populationChanged |= entry.surface == null;
                    entry.surface = surface;
                }
                this.problem = null;
            } catch (CompletionException failure) {
                if (this.problem == null) {
                    this.problem = "Voxy could not read terrain";
                    Sunflower.LOGGER.warn(this.problem, failure.getCause());
                }
                entry.nextRead = now + RETRY_NS;
            }
            entry.reading = null;
            // A change during this read can be behind the cursor by the time its result arrives.
            if (entry.nextRead != Long.MAX_VALUE) {
                this.nextReadIndex = Math.min(this.nextReadIndex, entry.index);
            }
        }
    }

    /**
     * Frees the places of the meshes that were uploaded or stopped, for {@link #buildMeshes} to start others in, and
     * has it run while any finished mesh waits for it.
     */
    private void collectMeshes() {
        if (this.pendingMeshes.removeIf(entry -> entry.meshing == null)) {
            this.nextUpdate = 0;
            return;
        }
        for (Entry entry : this.pendingMeshes) {
            if (entry.meshing.result.isDone()) {
                this.nextUpdate = 0;
                return;
            }
        }
    }

    /**
     * Finish an overdue split even when the frame's budget is spent. A whole tile in the TLAS would otherwise
     * cover the arriving sections. Other replacements can take several frames without exposing partial meshes.
     */
    private boolean buildMeshes(SectionBlasManager sections, SectionUpload upload) {
        int pendingColumns = this.columns(this.pendingMeshes);
        boolean changed = false;
        for (Entry entry : this.populated) {
            boolean split = entry.needsSplit();
            if (entry.surface == entry.meshed && entry.split == split) {
                entry.stopMeshing();
                continue;
            }

            boolean urgent = entry.covered > 0 && !entry.split && !entry.meshes.isEmpty();
            Meshing job = entry.meshing;
            if (job != null && (job.surface != entry.surface || job.split != split)) {
                entry.stopMeshing();
                if (this.pendingMeshes.remove(entry)) {
                    pendingColumns -= entry.columns();
                }
                job = null;
            }
            if (urgent && (job == null || !job.result.isDone())) {
                entry.stopMeshing();
                DistantMesher.Result result = this.mesher.sections(entry.tile, entry.surface, null, this.materials);
                job = new Meshing(entry, CompletableFuture.completedFuture(result));
                entry.meshing = job;
            }
            if (job == null) {
                if (pendingColumns < MAX_PENDING_MESH_COLUMNS) {
                    this.meshOnWorker(entry);
                    pendingColumns += entry.columns();
                }
                continue;
            }
            if (!job.result.isDone()) {
                continue;
            }

            DistantMesher.Result result = job.result.join();
            while (job.built.size() < result.geometries().size()) {
                DistantGeometry geometry = result.geometries().get(job.built.size());
                if (!urgent && !this.builder.canBuild(geometry)) {
                    break;
                }
                job.built.add(this.builder.build(entry.tile, geometry, sections.indices(), upload));
                this.buffers.release(geometry);
            }
            if (job.built.size() == result.geometries().size()) {
                entry.replace(result.retained());
                changed = true;
            }
        }
        return changed;
    }

    private void meshOnWorker(Entry entry) {
        DistantMesher mesher = this.workerMesher;
        DistantTile tile = entry.tile;
        DistantSurface surface = entry.surface;
        DistantSurface previous = entry.split && entry.meshed != null && entry.meshed.step() == surface.step()
                ? entry.meshed : null;
        boolean split = entry.needsSplit();
        DistantMaterials materials = this.materials;
        entry.meshing = new Meshing(entry, CompletableFuture.supplyAsync(
                () -> split ? mesher.sections(tile, surface, previous, materials) : mesher.whole(surface, materials),
                this.meshWorker));
        this.pendingMeshes.add(entry);
    }

    private void startReads(long now) {
        int pendingColumns = this.columns(this.pending);
        int first = this.nextReadIndex;
        this.nextReadIndex = this.order.size();
        for (int i = first; i < this.order.size(); i++) {
            if (pendingColumns >= MAX_PENDING_READ_COLUMNS) {
                this.nextReadIndex = Math.min(this.nextReadIndex, i);
                return;
            }
            Entry entry = this.order.get(i);
            if (entry.reading != null || entry.nextRead == Long.MAX_VALUE) {
                continue;
            }
            if (now < entry.nextRead) {
                this.nextUpdate = Math.min(this.nextUpdate, entry.nextRead);
                this.nextReadIndex = Math.min(this.nextReadIndex, i);
                continue;
            }

            VoxyWorld world = this.world;
            DistantTile tile = entry.tile;
            DistantTile.Sampling sampling = entry.sampling;
            entry.nextRead = Long.MAX_VALUE;
            DistantSurface previous = entry.surface;
            entry.reading = CompletableFuture.supplyAsync(() -> {
                if (entry.dropped) {
                    return DistantSurface.empty(sampling.step());
                }
                return world.read(tile, sampling, previous);
            }, this.worker);
            this.pending.add(entry);
            pendingColumns += entry.columns();
        }
    }

    private int columns(List<Entry> entries) {
        int columns = 0;
        for (Entry entry : entries) {
            columns += entry.columns();
        }
        return columns;
    }

    private boolean pickVisible(LongSet fullDetail) {
        List<DistantMesh> next = this.previouslyVisible;
        next.clear();
        this.farthest = 0;
        this.records = 0;
        for (Entry entry : this.populated) {
            for (int i = 0; i < entry.meshes.size(); i++) {
                DistantMesh mesh = entry.meshes.get(i);
                if (mesh.section() == null || !fullDetail.contains(mesh.section().asLong())) {
                    next.add(mesh);
                    this.records += mesh.layers().size();
                    this.farthest = entry.distance;
                }
            }
        }

        this.previouslyVisible = this.visible;
        this.visible = next;
        return !next.equals(this.previouslyVisible);
    }

    @Override
    public void close() {
        this.tiles.values().forEach(Entry::drop);
        this.tiles.clear();
        this.pending.clear();
        this.pendingMeshes.clear();
        this.order.clear();
        this.populated.clear();
        this.visible.clear();
        this.previouslyVisible.clear();
    }
}
