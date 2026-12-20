package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.scene.foliage.FoliageClassifier;
import com.synsenetwork.sunflower.client.scene.material.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.section.SectionBlasManager;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The tiles within reach of the camera in one world: which to read from Voxy, nearest first, which to build meshes
 * for, and which meshes stand in for full-detail sections that aren't in this frame's TLAS. Dropping a tile detaches
 * its pending read and mesh, so that they never reach the TLAS. The mesh worker makes the contents of the meshes,
 * and the render thread uploads and builds them. Once every tile is read and built, frames skip all of this until a
 * read or a mesh finishes, a retry is due, or the camera's tile, the full-detail coverage or the models change.
 */
final class DistantTiles implements AutoCloseable {
    /** Double the voxel width each time the distance doubles, starting with 2 blocks at 256 blocks. */
    private static final int FINE_RANGE = 256;
    private static final int MAX_STEP = 16;
    private static final int MAX_PENDING_READS = 32;
    /** Tiles being meshed on the mesh worker or holding contents that wait for the build budget, nearest first. */
    private static final int MAX_PENDING_MESHES = 8;
    /**
     * Tiles whose meshes are uploaded and built per frame, nearest first. A tile that full detail has just reached is
     * split at once and doesn't count, as its whole meshes would cover that detail.
     */
    private static final int TILE_BUILDS_PER_FRAME = 4;
    private static final long RETRY_NS = TimeUnit.SECONDS.toNanos(5);

    /** The contents of a tile's meshes being made from one surface, for one split and the models of one reload. */
    private record Meshing(DistantSurface surface, boolean split, DistantMaterials materials,
                           CompletableFuture<List<DistantGeometry>> geometries) {
        boolean isFor(Entry entry, DistantMaterials current) {
            return this.surface == entry.surface && this.split == entry.overlaps && this.materials == current;
        }
    }

    private static final class Entry {
        private final DistantTile tile;
        /** From the tile's centre to the centre of the camera's tile, in blocks. */
        private int distance;
        /** Voxel width in blocks. */
        private int step;
        private DistantTile.Sampling sampling;
        /** Whether a full-detail section lies in the tile this frame, so that its meshes have to be per section. */
        private boolean overlaps;
        private @Nullable CompletableFuture<DistantSurface> reading;
        /** Made on the mesh worker, or made and waiting for the build budget. */
        private @Nullable Meshing meshing;
        /** Read by the workers, which skip the reads and meshes of tiles that went out of reach meanwhile. */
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

        private boolean needsBuild() {
            return this.surface != this.meshed || this.surface != null && this.split != this.overlaps;
        }

        private void release() {
            this.meshes.forEach(DistantMesh::close);
            this.meshes = List.of();
            this.meshed = null;
        }

        private void stopMeshing() {
            if (this.meshing != null) {
                this.meshing.geometries.cancel(false);
                this.meshing = null;
            }
        }

        private void drop() {
            this.dropped = true;
            if (this.reading != null) {
                this.reading.cancel(false);
                this.reading = null;
            }
            this.stopMeshing();
            this.release();
        }
    }

    private final VoxyWorld world;
    private final ExecutorService worker;
    private final ExecutorService meshWorker;
    /** Only ever used on the mesh worker. */
    private final DistantMesher workerMesher = new DistantMesher();
    /** For the tiles that are split at once on the render thread. */
    private final DistantMesher mesher = new DistantMesher();
    private final DistantMeshBuilder builder;
    private final MaterialClassifier classifier;
    private final FoliageClassifier foliage;
    private DistantMaterials materials;
    private Map<DistantTile, Entry> tiles = new HashMap<>();
    /** Nearest first. */
    private List<Entry> order = List.of();
    /** Sections in this frame's TLAS, as {@link SectionPos#asLong}. */
    private final LongSet fullDetail = new LongOpenHashSet();
    private long coverageRevision = -1;
    /** Earliest retry in System.nanoTime(), 0 while work remains and Long.MAX_VALUE when settled. */
    private long nextUpdate;
    /** Entries with a pending read, also polled while the other tiles stand. */
    private final List<Entry> pending = new ArrayList<>(MAX_PENDING_READS);
    /** Entries whose meshes are being made, also polled while the other tiles stand. */
    private final List<Entry> pendingMeshes = new ArrayList<>(MAX_PENDING_MESHES);
    /** Geometry records of {@link #visible}, see {@link #recordCount}. */
    private int records;
    private List<DistantMesh> visible = new ArrayList<>();
    private List<DistantMesh> previouslyVisible = new ArrayList<>();
    private @Nullable DistantTile center;
    /** In blocks. */
    private int radius;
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

    void load(ChunkPos pos) {
        this.world.load(pos);
    }

    void unload(LevelChunk chunk) {
        this.world.unload(chunk);
    }

    /** Valid until the next update. */
    List<DistantMesh> meshes() {
        return this.visible;
    }

    /** Geometry records of the visible meshes, one per layer. */
    int recordCount() {
        return this.records;
    }

    /** How far the meshes reach in blocks, 0 while there are none. */
    int reachBlocks() {
        return Math.min(this.farthest, this.radius);
    }

    /** Why the last read failed, or null. */
    @Nullable String problem() {
        return this.problem;
    }

    /** @param radius in blocks */
    void beginFrame(ClientLevel level, Vec3 camera, int radius) {
        this.world.capture(level);

        // Following the camera tile by tile keeps the voxel widths, and with them the meshes, from changing at every
        // step near the border of two widths.
        DistantTile center = DistantTile.containing(Mth.floor(camera.x), Mth.floor(camera.z));
        if (radius != this.radius || !center.equals(this.center)) {
            this.orderTiles(center, radius);
        }
    }

    private void orderTiles(DistantTile center, int radius) {
        this.center = center;
        this.radius = radius;
        this.coverageRevision = -1;

        int half = DistantTile.SIZE / 2;
        DistantTile start = DistantTile.containing(center.x() - radius, center.z() - radius);
        Map<DistantTile, DistantTiles.Entry> next = new HashMap<>();
        for (int x = start.x(); x <= center.x() + radius; x += DistantTile.SIZE) {
            for (int z = start.z(); z <= center.z() + radius; z += DistantTile.SIZE) {
                int distance = (int) Math.hypot(x - center.x(), z - center.z());
                if (distance > radius + half) {
                    continue;
                }

                DistantTile tile = new DistantTile(x, z);
                Entry entry = this.tiles.remove(tile);
                if (entry == null) {
                    entry = new Entry(tile);
                }
                entry.distance = distance;
                entry.step = Math.clamp(Integer.highestOneBit(distance / (FINE_RANGE / 2)), 1, MAX_STEP);
                next.put(tile, entry);
            }
        }
        this.tiles.values().forEach(Entry::drop);
        this.pending.removeIf(entry -> entry.dropped);
        this.pendingMeshes.removeIf(entry -> entry.dropped);
        this.tiles = next;
        this.order = new ArrayList<>(next.values());
        this.order.sort(Comparator.comparingInt(entry -> entry.distance));

        int size = DistantTile.SIZE;
        for (DistantTiles.Entry entry : this.order) {
            DistantTile tile = entry.tile;
            DistantTile.Sampling sampling = new DistantTile.Sampling(entry.step,
                    next.getOrDefault(new DistantTile(tile.x() - size, tile.z()), entry).step,
                    next.getOrDefault(new DistantTile(tile.x() + size, tile.z()), entry).step,
                    next.getOrDefault(new DistantTile(tile.x(), tile.z() - size), entry).step,
                    next.getOrDefault(new DistantTile(tile.x(), tile.z() + size), entry).step);
            if (!sampling.equals(entry.sampling)) {
                entry.sampling = sampling;
                entry.nextRead = 0;
            }
        }
    }

    /**
     * After vanilla's section builds. Takes finished reads and meshes, builds meshes, starts new reads and picks this
     * frame's meshes. Returns whether they differ from the last frame's.
     */
    boolean update(SectionBlasManager sections) {
        // New models may also change which blocks are drawn and how, which the next reads measure again.
        if (!this.materials.isCurrent()) {
            this.nextUpdate = 0;
            this.materials = new DistantMaterials(this.classifier, this.foliage);
            for (DistantTiles.Entry entry : this.order) {
                entry.release();
                entry.nextRead = 0;
            }
        }
        if (this.coverageRevision != sections.revision()) {
            this.updateCoverage(sections);
            this.nextUpdate = 0;
        }
        this.world.drainChanges(tile -> {
            Entry entry = this.tiles.get(tile);
            if (entry != null) {
                this.nextUpdate = 0;
                entry.nextRead = 0;
            }
        });

        long now = System.nanoTime();
        this.collectReads(now);
        this.collectMeshes();
        if (now < this.nextUpdate) {
            return false;
        }
        this.nextUpdate = Long.MAX_VALUE;
        this.buildMeshes(sections);
        this.startReads(now);
        return this.pickVisible();
    }

    /** Matches the BLASes going into this frame's TLAS. A cave can't stand in for the hill above it. */
    private void updateCoverage(SectionBlasManager sections) {
        this.fullDetail.clear();
        for (DistantTiles.Entry entry : this.order) {
            entry.overlaps = false;
        }
        for (int i = 0; i < sections.instanceCount(); i++) {
            BlockPos origin = sections.instance(i).origin();
            DistantTiles.Entry entry = this.tiles.get(DistantTile.containing(origin.getX(), origin.getZ()));
            if (entry != null) {
                entry.overlaps = true;
                this.fullDetail.add(SectionPos.asLong(origin));
            }
        }
        this.coverageRevision = sections.revision();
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
                if (surface.isEmpty()) {
                    entry.surface = null;
                } else if (entry.surface == null || !entry.surface.sameAs(surface)) {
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
        for (DistantTiles.Entry entry : this.pendingMeshes) {
            if (entry.meshing.geometries.isDone()) {
                this.nextUpdate = 0;
                return;
            }
        }
    }

    /**
     * Old meshes stay until their replacement is built in the same frame, so that no tile ever goes missing. A tile
     * that full detail has just reached is meshed here and now, as its whole meshes would cover that detail until the
     * mesh worker had split it.
     */
    private void buildMeshes(SectionBlasManager sections) {
        int builds = 0;
        for (DistantTiles.Entry entry : this.order) {
            if (!entry.needsBuild()) {
                entry.stopMeshing();
                continue;
            }
            if (entry.surface == null) {
                entry.stopMeshing();
                entry.release();
                continue;
            }

            boolean coversFullDetail = entry.overlaps && !entry.split && !entry.meshes.isEmpty();
            List<DistantGeometry> geometries;
            if (coversFullDetail) {
                entry.stopMeshing();
                geometries = this.mesher.mesh(entry.tile, entry.surface, true, this.materials);
            } else {
                geometries = this.meshOnWorker(entry);
                if (geometries == null) {
                    continue;
                }
                if (builds == TILE_BUILDS_PER_FRAME) {
                    this.nextUpdate = 0;
                    continue;
                }
                entry.meshing = null;
                builds++;
            }

            entry.release();
            entry.meshes = this.builder.build(entry.tile, geometries, sections.indices());
            entry.meshed = entry.surface;
            entry.split = entry.overlaps;
        }
    }

    /**
     * The contents of the entry's meshes once the mesh worker has made them from what the entry has now, null until
     * then. Has the worker start, or start over, while there is room.
     */
    private @Nullable List<DistantGeometry> meshOnWorker(Entry entry) {
        if (entry.meshing != null && !entry.meshing.isFor(entry, this.materials)) {
            entry.stopMeshing();
            this.pendingMeshes.remove(entry);
        }
        if (entry.meshing != null) {
            return entry.meshing.geometries.isDone() ? entry.meshing.geometries.join() : null;
        }
        if (this.pendingMeshes.size() == MAX_PENDING_MESHES) {
            return null;
        }

        DistantMesher mesher = this.workerMesher;
        DistantTile tile = entry.tile;
        DistantSurface surface = entry.surface;
        boolean split = entry.overlaps;
        DistantMaterials materials = this.materials;
        entry.meshing = new Meshing(surface, split, materials, CompletableFuture.supplyAsync(
                () -> entry.dropped ? List.of() : mesher.mesh(tile, surface, split, materials), this.meshWorker));
        this.pendingMeshes.add(entry);
        return null;
    }

    private void startReads(long now) {
        for (DistantTiles.Entry entry : this.order) {
            if (this.pending.size() == MAX_PENDING_READS) {
                return;
            }
            if (entry.reading != null || now < entry.nextRead) {
                continue;
            }

            VoxyWorld world = this.world;
            DistantTile tile = entry.tile;
            DistantTile.Sampling sampling = entry.sampling;
            entry.nextRead = Long.MAX_VALUE;
            entry.reading = CompletableFuture.supplyAsync(
                    () -> entry.dropped ? DistantSurface.empty(sampling.step()) : world.read(tile, sampling),
                    this.worker);
            this.pending.add(entry);
        }
    }

    private boolean pickVisible() {
        List<DistantMesh> next = this.previouslyVisible;
        next.clear();
        this.farthest = 0;
        this.records = 0;
        for (DistantTiles.Entry entry : this.order) {
            // A tile left at 0 waits for a free read, and the read that frees it resets nextUpdate in collectReads.
            if (entry.nextRead != 0) {
                this.nextUpdate = Math.min(this.nextUpdate, entry.nextRead);
            }
            for (DistantMesh mesh : entry.meshes) {
                if (mesh.section() == null || !this.fullDetail.contains(mesh.section().asLong())) {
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
        this.world.close();
        this.tiles.values().forEach(Entry::drop);
        this.tiles.clear();
        this.pending.clear();
        this.pendingMeshes.clear();
        this.order = List.of();
        this.visible.clear();
        this.previouslyVisible.clear();
    }
}
