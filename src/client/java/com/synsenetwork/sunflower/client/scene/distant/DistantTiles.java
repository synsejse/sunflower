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
 * its pending read, so that it never reaches the TLAS.
 */
final class DistantTiles implements AutoCloseable {
    /** Double the voxel width each time the distance doubles, starting with 2 blocks at 256 blocks. */
    private static final int FINE_RANGE = 256;
    private static final int MAX_STEP = 16;
    private static final int MAX_PENDING_READS = 32;
    /**
     * Tiles whose meshes are built per frame, nearest first. A tile that full detail has just reached is split at once
     * and doesn't count, as its whole meshes would cover that detail.
     */
    private static final int TILE_BUILDS_PER_FRAME = 4;
    private static final long RETRY_NS = TimeUnit.SECONDS.toNanos(5);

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
        /** Read by the worker, which skips the reads of tiles that went out of reach meanwhile. */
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

        private void drop() {
            this.dropped = true;
            if (this.reading != null) {
                this.reading.cancel(false);
                this.reading = null;
            }
            this.release();
        }
    }

    private final VoxyWorld world;
    private final ExecutorService worker;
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
    private List<DistantMesh> visible = new ArrayList<>();
    private List<DistantMesh> previouslyVisible = new ArrayList<>();
    private @Nullable DistantTile center;
    /** In blocks. */
    private int radius;
    /** Distance of the farthest tile with a visible mesh, in blocks. */
    private int farthest;
    private @Nullable String problem;

    DistantTiles(VoxyWorld world, ExecutorService worker, DistantMeshBuilder builder, MaterialClassifier classifier,
                 FoliageClassifier foliage) {
        this.world = world;
        this.worker = worker;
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
     * After vanilla's section builds. Takes finished reads, builds meshes, starts new reads and picks this frame's
     * meshes. Returns whether they differ from the last frame's.
     */
    boolean update(SectionBlasManager sections) {
        // New models may also change which blocks are drawn and how, which the next reads measure again.
        if (!this.materials.isCurrent()) {
            this.materials = new DistantMaterials(this.classifier, this.foliage);
            for (DistantTiles.Entry entry : this.order) {
                entry.release();
                entry.nextRead = 0;
            }
        }
        if (this.coverageRevision != sections.revision()) {
            this.updateCoverage(sections);
        }
        this.world.drainChanges(tile -> {
            Entry entry = this.tiles.get(tile);
            if (entry != null) {
                entry.nextRead = 0;
            }
        });

        long now = System.nanoTime();
        this.collectReads(now);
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
        for (DistantTiles.Entry entry : this.order) {
            if (entry.reading == null || !entry.reading.isDone()) {
                continue;
            }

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

    /** Old meshes stay until their replacement is built in the same frame, so that no tile ever goes missing. */
    private void buildMeshes(SectionBlasManager sections) {
        int builds = 0;
        for (DistantTiles.Entry entry : this.order) {
            if (!entry.needsBuild()) {
                continue;
            }
            if (entry.surface == null) {
                entry.release();
                continue;
            }

            boolean coversFullDetail = entry.overlaps && !entry.split && !entry.meshes.isEmpty();
            if (!coversFullDetail && builds == TILE_BUILDS_PER_FRAME) {
                continue;
            }

            entry.release();
            entry.meshes = entry.overlaps
                    ? this.builder.buildSections(entry.tile, entry.surface, this.materials, sections.indices())
                    : this.builder.build(entry.tile, entry.surface, this.materials, sections.indices());
            entry.meshed = entry.surface;
            entry.split = entry.overlaps;
            if (!coversFullDetail) {
                builds++;
            }
        }
    }

    private void startReads(long now) {
        int pending = 0;
        for (DistantTiles.Entry entry : this.order) {
            if (entry.reading != null) {
                pending++;
            }
        }

        for (DistantTiles.Entry entry : this.order) {
            if (pending == MAX_PENDING_READS) {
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
            pending++;
        }
    }

    private boolean pickVisible() {
        List<DistantMesh> next = this.previouslyVisible;
        next.clear();
        this.farthest = 0;
        for (DistantTiles.Entry entry : this.order) {
            for (DistantMesh mesh : entry.meshes) {
                if (mesh.section() == null || !this.fullDetail.contains(mesh.section().asLong())) {
                    next.add(mesh);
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
        this.order = List.of();
        this.visible.clear();
        this.previouslyVisible.clear();
    }
}
