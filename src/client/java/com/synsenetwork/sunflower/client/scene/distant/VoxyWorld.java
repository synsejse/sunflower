package com.synsenetwork.sunflower.client.scene.distant;

import me.cortex.voxy.client.VoxyClientInstance;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * One Voxy world, opened through Voxy's own storage config and world identifier. The render thread hands it the
 * chunks that arrive and depart, and the worker reads tiles out of it through {@link VoxyMesher}.
 */
final class VoxyWorld implements AutoCloseable {
    /** Chunks whose sections are copied into Voxy per frame. */
    private static final int CAPTURES_PER_FRAME = 4;

    /** Voxy's own workers for storage. No Sodium chunk builder shares this pool on Vulkan. */
    private static final class Storage extends VoxyClientInstance {
        @Override
        public void updateDedicatedThreads() {
            this.setNumThreads(Math.max(1, VoxyConfig.CONFIG.serviceThreads));
        }
    }

    private final Storage storage;
    private final WorldEngine world;
    private final VoxyMesher mesher;
    /** Loaded chunks that haven't been copied into Voxy yet, oldest first. */
    private final Set<ChunkPos> pending = new LinkedHashSet<>();
    /** Added by Voxy's workers. */
    private final Set<DistantTile> changed = ConcurrentHashMap.newKeySet();
    private boolean closed;

    /** @param vanillaChunks render distance, whose chunks may have arrived before distant terrain was switched on */
    VoxyWorld(ClientLevel level, ChunkPos center, int vanillaChunks) {
        this.storage = new Storage();
        try {
            this.world = this.storage.getOrCreate(WorldIdentifier.of(level), true);
            this.mesher = new VoxyMesher(level, this.world);
            this.world.setDirtyCallback((section, flags, children) -> {
                if (section.lvl > 1) {
                    return;
                }

                // The four surrounding tiles may have taken their border samples from this section.
                int span = VoxyGrid.SECTION << section.lvl;
                int x = section.x * span;
                int z = section.z * span;
                this.changed.add(DistantTile.containing(x, z));
                this.changed.add(DistantTile.containing(x - 1, z));
                this.changed.add(DistantTile.containing(x + span, z));
                this.changed.add(DistantTile.containing(x, z - 1));
                this.changed.add(DistantTile.containing(x, z + span));
            });
        } catch (RuntimeException | LinkageError failure) {
            this.storage.shutdown();
            throw failure;
        }

        for (int x = center.x() - vanillaChunks; x <= center.x() + vanillaChunks; x++) {
            for (int z = center.z() - vanillaChunks; z <= center.z() + vanillaChunks; z++) {
                this.pending.add(new ChunkPos(x, z));
            }
        }
    }

    void load(ChunkPos pos) {
        this.pending.add(pos);
    }

    /** Vanilla is about to drop this column. Voxy takes a snapshot before its light data disappears. */
    void unload(LevelChunk chunk) {
        this.pending.remove(chunk.getPos());
        this.storage.getIngestService().enqueueIngest(this.world, chunk);
    }

    /**
     * Copies loaded chunks into Voxy once their light has arrived. Vanilla keeps a ring of chunks beyond the ones it
     * compiles, which would otherwise only reach Voxy when they unload.
     */
    void capture(ClientLevel level) {
        LevelLightEngine light = level.getLightEngine();
        int remaining = CAPTURES_PER_FRAME;
        Iterator<ChunkPos> iterator = this.pending.iterator();
        while (iterator.hasNext() && remaining > 0) {
            ChunkPos pos = iterator.next();
            LevelChunk chunk = level.getChunkSource().getChunk(pos.x(), pos.z(), ChunkStatus.FULL, false);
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

    /** Hands on every tile that Voxy changed, also those out of reach. A later visit reads those afresh anyway. */
    void drainChanges(Consumer<DistantTile> changedTile) {
        Iterator<DistantTile> iterator = this.changed.iterator();
        while (iterator.hasNext()) {
            DistantTile tile = iterator.next();
            iterator.remove();
            changedTile.accept(tile);
        }
    }

    /** Worker only. Close waits for a read to finish before it lets go of the world. */
    synchronized DistantSurface read(DistantTile tile, DistantTile.Sampling sampling,
                                     @Nullable DistantSurface previous) {
        if (this.closed) {
            return DistantSurface.empty(sampling.step());
        }
        return this.mesher.read(tile, sampling, previous);
    }

    @Override
    public synchronized void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.world.releaseRef();
        this.storage.shutdown();
    }
}
