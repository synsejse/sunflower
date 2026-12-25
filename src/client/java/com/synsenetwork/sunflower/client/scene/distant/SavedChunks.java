package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.Sunflower;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import net.minecraft.SharedConstants;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.ticks.ProtoChunkTicks;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the finished chunks of a singleplayer world into Voxy, nearest first, so that distant terrain doesn't only show
 * what the client has received. When it is through a dimension, it leaves the time in a file next to Voxy's, and from
 * then on only reads what was saved later. The chunks come out of the running server's storage, which upgrades old ones
 * and knows of those that aren't written yet.
 */
final class SavedChunks implements AutoCloseable {
    /** Width in chunks of the tiles that are read at a time. */
    private static final int TILE = 8;
    private static final int REGION = 32;
    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    /** A region file begins with one table of where its chunks lie, 0 for none, and one of the seconds of saving. */
    private static final int REGION_TABLE_BYTES = REGION * REGION * Integer.BYTES;
    /** Leaves most of the processor to the game and to Voxy's own workers. */
    private static final int WORKERS = Math.max(1, Runtime.getRuntime().availableProcessors() / 4);
    /** Sections that may wait for Voxy before the next tile is read. */
    private static final int MAX_WAITING_SECTIONS = 10_000;
    private static final long WAITING_POLL_NANOS = 5_000_000L;
    /** The server never answers once it has stopped, so nobody waits longer than this without looking up. */
    private static final int READ_POLL_MILLIS = 50;

    /** Position in tiles, and the chunks to read there. */
    private record Tile(int x, int z, List<ChunkPos> chunks) {
        /** Squared distance in chunks from its middle. */
        double distanceTo(ChunkPos chunk) {
            double x = (this.x + 0.5) * TILE - chunk.x();
            double z = (this.z + 0.5) * TILE - chunk.z();
            return x * x + z * z;
        }
    }

    /** A finished chunk, and the same as vanilla's light engine takes it. */
    private record Saved(SerializableChunkData data, ProtoChunk blocks) {
    }

    private final ServerLevel level;
    private final ChunkMap storage;
    private final Path regions;
    private final WorldEngine world;
    private final VoxelIngestService ingest;
    private final Set<ChunkPos> received;
    private final Path timeFile;
    private final CompoundTag upgradeContext;
    private final ExecutorService workers = Executors.newFixedThreadPool(WORKERS,
            Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name("Sunflower saved chunks ", 0).factory());
    private final Instant start = Instant.now();
    private final AtomicInteger tilesDone = new AtomicInteger();
    private final AtomicInteger chunksRead = new AtomicInteger();
    /** 0 until the chunks are listed. */
    private volatile int tileCount;
    private volatile boolean stopped;

    /**
     * @param regions  folder with the region files of the level
     * @param received chunks that Voxy gets from the client, which may be newer than the save. Grows meanwhile
     * @param timeFile gets the second in which a complete reading began
     */
    SavedChunks(ServerLevel level, Path regions, WorldEngine world, VoxelIngestService ingest, Set<ChunkPos> received,
                Path timeFile, ChunkPos center) {
        this.level = level;
        this.storage = level.getChunkSource().chunkMap;
        this.regions = regions;
        this.world = world;
        this.ingest = ingest;
        this.received = received;
        this.timeFile = timeFile;
        this.upgradeContext = ChunkMap.getChunkDataFixContextTag(level.dimension(),
                level.getChunkSource().getGenerator().getTypeNameForDataFixer());

        CompletableFuture<Queue<Tile>> tiles = CompletableFuture.supplyAsync(() -> this.tiles(center), this.workers);
        for (int i = 0; i < WORKERS; i++) {
            this.workers.execute(() -> this.work(tiles.join()));
        }
        this.workers.shutdown();
    }

    /** From 0 to 1. */
    float progress() {
        int count = this.tileCount;
        return count == 0 ? 0 : (float) this.tilesDone.get() / count;
    }

    boolean isRunning() {
        return !this.workers.isTerminated();
    }

    /** Voxy's world may only be closed after this, which waits for the chunks that are being read. */
    @Override
    public void close() {
        this.stopped = true;
        this.workers.close();
    }

    /** Nearest first. */
    private Queue<Tile> tiles(ChunkPos center) {
        Map<ChunkPos, Tile> tiles = new HashMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(this.regions)) {
            long lastSecond = this.lastSecond();
            for (Path file : files) {
                this.addChunks(file, lastSecond, tiles);
            }
        } catch (IOException failure) {
            Sunflower.LOGGER.warn("Distant terrain can't list the chunks of this world", failure);
            return new ConcurrentLinkedQueue<>();
        }

        List<Tile> sorted = new ArrayList<>(tiles.values());
        sorted.sort(Comparator.comparingDouble(tile -> tile.distanceTo(center)));
        this.tileCount = sorted.size();
        return new ConcurrentLinkedQueue<>(sorted);
    }

    /** In which the last complete reading began, or 0 if there was none. */
    private long lastSecond() throws IOException {
        if (!Files.exists(this.timeFile)) {
            return 0;
        }
        try {
            return Long.parseLong(Files.readString(this.timeFile).strip());
        } catch (NumberFormatException cutOff) {
            return 0;
        }
    }

    /** Sorts the chunks of a region file into tiles, but only those that were saved in the given second or later. */
    private void addChunks(Path file, long sinceSecond, Map<ChunkPos, Tile> tiles) throws IOException {
        Matcher name = REGION_FILE.matcher(file.getFileName().toString());
        if (!name.matches()) {
            return;
        }

        ByteBuffer tables;
        try (InputStream in = Files.newInputStream(file)) {
            tables = ByteBuffer.wrap(in.readNBytes(2 * REGION_TABLE_BYTES));
        }
        if (tables.remaining() < 2 * REGION_TABLE_BYTES) {
            // Without a chunk so far.
            return;
        }

        int regionX = Integer.parseInt(name.group(1)) * REGION;
        int regionZ = Integer.parseInt(name.group(2)) * REGION;
        for (int i = 0; i < REGION * REGION; i++) {
            int position = tables.getInt(i * Integer.BYTES);
            long second = Integer.toUnsignedLong(tables.getInt(REGION_TABLE_BYTES + i * Integer.BYTES));
            if (position == 0 || second < sinceSecond) {
                continue;
            }
            ChunkPos chunk = new ChunkPos(regionX + i % REGION, regionZ + i / REGION);
            ChunkPos tile = new ChunkPos(Math.floorDiv(chunk.x(), TILE), Math.floorDiv(chunk.z(), TILE));
            tiles.computeIfAbsent(tile, pos -> new Tile(pos.x(), pos.z(), new ArrayList<>())).chunks.add(chunk);
        }
    }

    private void work(Queue<Tile> tiles) {
        while (!this.stopped) {
            Tile tile = tiles.poll();
            if (tile == null) {
                return;
            }
            this.read(tile);
            while (this.ingest.getTaskCount() > MAX_WAITING_SECTIONS && !this.stopped) {
                LockSupport.parkNanos(WAITING_POLL_NANOS);
            }
        }
    }

    private void read(Tile tile) {
        Map<ChunkPos, Saved> chunks = this.load(tile);
        LevelLightEngine light = null;
        if (chunks.values().stream().anyMatch(chunk -> !chunk.data.lightCorrect())) {
            light = this.light(chunks);
        }
        for (Map.Entry<ChunkPos, Saved> chunk : chunks.entrySet()) {
            if (!this.stopped && !this.received.contains(chunk.getKey())) {
                this.store(chunk.getKey(), chunk.getValue().data, light);
                this.chunksRead.incrementAndGet();
            }
        }

        if (!this.stopped && this.tilesDone.incrementAndGet() == this.tileCount) {
            this.finish();
        }
    }

    private Map<ChunkPos, Saved> load(Tile tile) {
        Map<ChunkPos, CompletableFuture<Optional<CompoundTag>>> reads = new HashMap<>();
        for (ChunkPos pos : tile.chunks) {
            if (!this.received.contains(pos)) {
                reads.put(pos, this.storage.read(pos));
            }
        }

        Map<ChunkPos, Saved> chunks = new HashMap<>();
        for (Map.Entry<ChunkPos, CompletableFuture<Optional<CompoundTag>>> read : reads.entrySet()) {
            try {
                Optional<CompoundTag> tag = this.await(read.getValue());
                Saved chunk = tag.isEmpty() ? null : this.parse(read.getKey(), tag.get());
                if (chunk != null) {
                    chunks.put(read.getKey(), chunk);
                }
            } catch (ExecutionException | RuntimeException failure) {
                Sunflower.LOGGER.warn("Distant terrain can't read chunk {}", read.getKey(), failure);
            }
        }
        return chunks;
    }

    private Optional<CompoundTag> await(CompletableFuture<Optional<CompoundTag>> read) throws ExecutionException {
        while (!this.stopped) {
            try {
                return read.get(READ_POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException stillReading) {
                // Look whether the world is being closed.
            } catch (InterruptedException closing) {
                this.stopped = true;
            }
        }
        return Optional.empty();
    }

    /** Null for a chunk that the world generator hasn't finished. */
    private @Nullable Saved parse(ChunkPos pos, CompoundTag tag) {
        CompoundTag upgraded = this.storage.upgradeChunkTag(tag, -1, this.upgradeContext,
                SharedConstants.getCurrentVersion().dataVersion().version());
        if (SerializableChunkData.getChunkStatusFromTag(upgraded) != ChunkStatus.FULL) {
            return null;
        }

        SerializableChunkData data = SerializableChunkData.parse(this.level, this.level.palettedContainerFactory(),
                upgraded);
        LevelChunkSection[] sections = new LevelChunkSection[this.level.getSectionsCount()];
        for (SerializableChunkData.SectionData section : data.sectionData()) {
            if (section.chunkSection() != null) {
                sections[this.level.getSectionIndexFromSectionY(section.y())] = section.chunkSection();
            }
        }
        return new Saved(data, new ProtoChunk(pos, UpgradeData.EMPTY, sections, new ProtoChunkTicks<>(),
                new ProtoChunkTicks<>(), this.level, this.level.palettedContainerFactory(), null));
    }

    /**
     * Map editors leave light out, and vanilla works it out when somebody comes near. This does the same for the chunks
     * of one tile, without what would shine in from its neighbours.
     */
    private LevelLightEngine light(Map<ChunkPos, Saved> chunks) {
        LevelLightEngine light = new LevelLightEngine(new LightChunkGetter() {
            @Override
            public @Nullable LightChunk getChunkForLighting(int x, int z) {
                Saved chunk = chunks.get(new ChunkPos(x, z));
                return chunk == null ? null : chunk.blocks;
            }

            @Override
            public BlockGetter getLevel() {
                return SavedChunks.this.level;
            }
        }, true, this.level.dimensionType().hasSkyLight());

        for (Map.Entry<ChunkPos, Saved> chunk : chunks.entrySet()) {
            ProtoChunk blocks = chunk.getValue().blocks;
            blocks.initializeLightSources();
            for (int i = 0; i < blocks.getSectionsCount(); i++) {
                if (!blocks.getSection(i).hasOnlyAir()) {
                    light.updateSectionStatus(
                            SectionPos.of(chunk.getKey(), blocks.getSectionYFromSectionIndex(i)), false);
                }
            }
        }
        for (ChunkPos pos : chunks.keySet()) {
            light.propagateLightSources(pos);
        }
        light.runLightUpdates();
        return light;
    }

    /** @param light what the chunk gets if it was saved without */
    private void store(ChunkPos pos, SerializableChunkData chunk, @Nullable LevelLightEngine light) {
        for (SerializableChunkData.SectionData section : chunk.sectionData()) {
            if (section.chunkSection() == null) {
                continue;
            }
            DataLayer block = section.blockLight();
            DataLayer sky = section.skyLight();
            if (!chunk.lightCorrect()) {
                SectionPos sectionPos = SectionPos.of(pos, section.y());
                block = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
                sky = light.getLayerListener(LightLayer.SKY).getDataLayerData(sectionPos);
            }
            VoxelIngestService.rawIngest(this.world, section.chunkSection(), pos.x(), section.y(), pos.z(), block, sky);
        }
    }

    private void finish() {
        try {
            Files.createDirectories(this.timeFile.getParent());
            Files.writeString(this.timeFile, Long.toString(this.start.getEpochSecond()));
            Sunflower.LOGGER.info("Read {} saved chunks for distant terrain in {} ms", this.chunksRead.get(),
                    Duration.between(this.start, Instant.now()).toMillis());
        } catch (IOException failure) {
            Sunflower.LOGGER.warn("Distant terrain will read the same chunks again next time", failure);
        }
    }
}
