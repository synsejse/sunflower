package com.synsenetwork.sunflower.client.scene.distant;

import me.cortex.voxy.client.VoxyClientInstance;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * One Voxy world, opened through Voxy's own storage config and world identifier. The render thread hands it the
 * chunks that arrive, change and depart, and the worker reads tiles out of it through {@link VoxyMesher} and closes it.
 */
final class VoxyWorld implements AutoCloseable {
    /** Chunks whose sections are copied into Voxy per frame. */
    private static final int CAPTURES_PER_FRAME = 4;
    /** How long closing waits for Voxy to store the chunks that it was handed. */
    private static final long MAX_STORING_NANOS = 10_000_000_000L;
    private static final long STORING_POLL_NANOS = 5_000_000L;
    /** Lies next to Voxy's own files of a dimension, and goes with them. */
    private static final String READ_CHUNKS_FILE = "sunflower-read-chunks.bin";

    /** Origin in blocks and voxel width of a changed column of sections. */
    record Change(int x, int z, int step) {
        int span() {
            return VoxyGrid.SECTION * this.step;
        }

        /** Each of the four strips in VoxyMesher can come from another voxel width, even within this column. */
        boolean affects(DistantTile tile, DistantTile.Sampling sampling) {
            int west = tile.x() - this.x;
            int north = tile.z() - this.z;
            int east = west + DistantTile.SIZE;
            int south = north + DistantTile.SIZE;
            int span = this.span();
            boolean overlapsX = west < span && east > 0;
            boolean overlapsZ = north < span && south > 0;
            return overlapsX && overlapsZ && sampling.step() == this.step
                    || overlapsZ && west > 0 && west <= span && sampling.west() == this.step
                    || overlapsZ && east >= 0 && east < span && sampling.east() == this.step
                    || overlapsX && north > 0 && north <= span && sampling.north() == this.step
                    || overlapsX && south >= 0 && south < span && sampling.south() == this.step;
        }
    }

    /** Voxy's own workers for storage. No Sodium chunk builder shares this pool on Vulkan. */
    private static final class Storage extends VoxyClientInstance {
        @Override
        public void updateDedicatedThreads() {
            this.setNumThreads(Math.max(1, VoxyConfig.CONFIG.serviceThreads));
        }
    }

    private final ClientLevel level;
    private final WorldIdentifier id;
    private final Storage storage;
    private final WorldEngine world;
    private final VoxyMesher mesher;
    /** Loaded chunks that haven't been copied into Voxy yet, oldest first. */
    private final Set<ChunkPos> pending = new LinkedHashSet<>();
    /** Loaded chunks whose blocks changed after they were copied. */
    private final Set<ChunkPos> outdated = new HashSet<>();
    /** Chunks that Voxy has from the client or gets soon, which the workers of {@link SavedChunks} look up. */
    private final Set<ChunkPos> received = ConcurrentHashMap.newKeySet();
    private @Nullable SavedChunks saved;
    /** Added by Voxy's workers. */
    private final Set<Change> changed = ConcurrentHashMap.newKeySet();

    /** @param vanillaChunks render distance, whose chunks may have arrived before distant terrain was switched on */
    VoxyWorld(ClientLevel level, ChunkPos center, int vanillaChunks) {
        this.level = level;
        this.id = WorldIdentifier.of(level);
        this.storage = new Storage();
        try {
            this.world = this.storage.getOrCreate(this.id, true);
            this.mesher = new VoxyMesher(level, this.world);
            this.world.setDirtyCallback((section, flags, children) -> {
                // Coalesce the vertical stack before expanding coarse sections into several tiles each.
                int step = 1 << section.lvl;
                int span = VoxyGrid.SECTION * step;
                this.changed.add(new Change(section.x * span, section.z * span, step));
            });
        } catch (RuntimeException | LinkageError failure) {
            this.storage.shutdown();
            throw failure;
        }

        for (int x = center.x() - vanillaChunks; x <= center.x() + vanillaChunks; x++) {
            for (int z = center.z() - vanillaChunks; z <= center.z() + vanillaChunks; z++) {
                // The level itself always claims to have a chunk.
                if (level.getChunkSource().hasChunk(x, z)) {
                    this.load(new ChunkPos(x, z));
                }
            }
        }
    }

    /**
     * Starts reading what Voxy doesn't have from the save yet and the client hasn't received. Goes on until all of it
     * is read or the world closes. On a server there is nothing to read.
     */
    void readSave(ChunkPos center) {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        ServerLevel serverLevel = server == null ? null : server.getLevel(this.level.dimension());
        if (serverLevel == null) {
            return;
        }

        Path regions = DimensionType.getStorageFolder(this.level.dimension(), server.getWorldPath(LevelResource.ROOT))
                .resolve("region");
        Path readFile = this.storage.getStorageBasePath().resolve(this.id.getWorldId()).resolve(READ_CHUNKS_FILE);
        if (Files.isDirectory(regions)) {
            this.saved = new SavedChunks(serverLevel, regions, this.world, this.storage.getIngestService(),
                    this.received, readFile, center);
        }
    }

    /** How much of the save is read, from 0 to 1, or null if nobody is reading it. */
    @Nullable Float saveProgress() {
        return this.saved != null && this.saved.isRunning() ? this.saved.progress() : null;
    }

    void load(ChunkPos pos) {
        this.pending.add(pos);
        this.received.add(pos);
    }

    void blockChanged(ChunkPos pos) {
        if (!this.pending.contains(pos)) {
            this.outdated.add(pos);
        }
    }

    /** Copies this column again soon, although vanilla keeps it. */
    void renew(ChunkPos pos) {
        this.outdated.remove(pos);
        this.pending.add(pos);
    }

    /** Vanilla is about to drop this column. Voxy takes a snapshot before its light data disappears. */
    void unload(LevelChunk chunk) {
        this.pending.remove(chunk.getPos());
        this.outdated.remove(chunk.getPos());
        this.storage.getIngestService().enqueueIngest(this.world, chunk);
    }

    /**
     * Copies loaded chunks into Voxy once their light has arrived. Vanilla keeps a ring of chunks beyond the ones it
     * compiles, which would otherwise only reach Voxy when they unload.
     */
    void capture() {
        this.capture(CAPTURES_PER_FRAME);
    }

    /** Copies what Voxy is missing before the level goes away, which drops its chunks without unloading them. */
    void captureRest() {
        this.pending.addAll(this.outdated);
        this.outdated.clear();
        this.capture(this.pending.size());
    }

    private void capture(int limit) {
        LevelLightEngine light = this.level.getLightEngine();
        int remaining = limit;
        Iterator<ChunkPos> iterator = this.pending.iterator();
        while (iterator.hasNext() && remaining > 0) {
            ChunkPos pos = iterator.next();
            LevelChunk chunk = this.level.getChunkSource().getChunk(pos.x(), pos.z(), ChunkStatus.FULL, false);
            if (chunk == null) {
                iterator.remove();
                continue;
            }
            if (!light.lightOnInColumn(SectionPos.getZeroNode(pos.x(), pos.z()))) {
                continue;
            }

            iterator.remove();
            remaining--;
            int y = chunk.getMinSectionY();
            for (LevelChunkSection section : chunk.getSections()) {
                SectionPos sectionPos = SectionPos.of(pos, y);
                DataLayer block = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
                DataLayer sky = light.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
                VoxelIngestService.rawIngest(this.world, section.copy(), pos.x(), y++, pos.z(),
                        block == null ? null : block.copy(), sky == null ? null : sky.copy());
            }
        }
    }

    /** The render thread knows which tiles read each voxel width, including at the borders. */
    void drainChanges(Consumer<Change> consumer) {
        Iterator<Change> iterator = this.changed.iterator();
        while (iterator.hasNext()) {
            Change change = iterator.next();
            iterator.remove();
            consumer.accept(change);
        }
    }

    /** Worker only. */
    DistantSurface read(DistantTile tile, DistantTile.Sampling sampling, @Nullable DistantSurface previous) {
        return this.mesher.read(tile, sampling, previous);
    }

    /** Worker only, after the last read. Takes up to a second even when idle, as Voxy waits for a thread that sleeps. */
    @Override
    public void close() {
        if (this.saved != null) {
            this.saved.close();
        }
        // Voxy forgets what is still queued when it shuts down.
        long deadline = System.nanoTime() + MAX_STORING_NANOS;
        VoxelIngestService ingest = this.storage.getIngestService();
        while (ingest.getTaskCount() > 0 && System.nanoTime() < deadline) {
            LockSupport.parkNanos(STORING_POLL_NANOS);
        }
        boolean isStored = ingest.getTaskCount() == 0;

        this.world.releaseRef();
        this.storage.shutdown();
        if (this.saved != null && isStored) {
            this.saved.remember();
        }
    }
}
