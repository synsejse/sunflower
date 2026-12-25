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
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the finished chunks of a singleplayer world into Voxy, nearest first, so that distant terrain doesn't only show
 * what the client has received. {@link ReadChunks} keeps those that Voxy has from it, and only the others are read. The
 * chunks come out of the running server's storage, which upgrades old ones and knows of those that aren't written yet.
 */
final class SavedChunks implements AutoCloseable {
    /** Width in chunks of the tiles that are read at a time. */
    private static final int TILE = 8;
    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    /** A region file begins with one table of where its chunks lie, 0 for none, and one of the seconds of saving. */
    private static final int REGION_TABLE_BYTES = ReadChunks.REGION * ReadChunks.REGION * Integer.BYTES;
    /** Leaves most of the processor to the game and to Voxy's own workers. */
    private static final int WORKERS = Math.max(1, Runtime.getRuntime().availableProcessors() / 4);
    /** Sections that may wait for Voxy before the next tile is read. */
    private static final int MAX_WAITING_SECTIONS = 10_000;
    private static final long WAITING_POLL_NANOS = 5_000_000L;
    /** The server never answers once it has stopped, so nobody waits longer than this without looking up. */
    private static final int READ_POLL_MILLIS = 50;

    /** Position in tiles, and the chunks to read there with the seconds in which they were saved. */
    private record Tile(int x, int z, Map<ChunkPos, Integer> chunks) {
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
    private final Path readFile;
    private final CompoundTag upgradeContext;
    private final ExecutorService workers = Executors.newFixedThreadPool(WORKERS,
            Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name("Sunflower saved chunks ", 0).factory());
    private final Instant start = Instant.now();
    /** Held while the server reads chunks for us. */
    private final Lock serverReads = new ReentrantLock();
    private final AtomicInteger tilesDone = new AtomicInteger();
    private final AtomicInteger chunksRead = new AtomicInteger();
    /** 0 until the chunks are listed. */
    private volatile int tileCount;
    /** Null until then too, and for good if that fails. */
    private volatile @Nullable ReadChunks readChunks;
    private volatile boolean stopped;

    /**
     * @param regions  folder with the region files of the level
     * @param received chunks that Voxy gets from the client, which may be newer than the save. Grows meanwhile
     * @param readFile for {@link ReadChunks}
     */
    SavedChunks(ServerLevel level, Path regions, WorldEngine world, VoxelIngestService ingest, Set<ChunkPos> received,
                Path readFile, ChunkPos center) {
        this.level = level;
        this.storage = level.getChunkSource().chunkMap;
        this.regions = regions;
        this.world = world;
        this.ingest = ingest;
        this.received = received;
        this.readFile = readFile;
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

    /** Notes what has been read, for next time. Only once it is closed and Voxy has stored all that it was given. */
    void remember() {
        if (this.readChunks == null) {
            return;
        }
        try {
            this.readChunks.save();
        } catch (IOException failure) {
            Sunflower.LOGGER.warn("Distant terrain will read the same chunks again next time", failure);
        }
    }

    /** Nearest first. */
    private Queue<Tile> tiles(ChunkPos center) {
        Map<ChunkPos, Tile> tiles = new HashMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(this.regions)) {
            this.readChunks = new ReadChunks(this.readFile);
            for (Path file : files) {
                try {
                    this.addChunks(file, tiles);
                } catch (IOException failure) {
                    Sunflower.LOGGER.warn("Distant terrain can't list the chunks of {}", file, failure);
                }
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

    /** Sorts the chunks of a region file that haven't been read into tiles. */
    private void addChunks(Path file, Map<ChunkPos, Tile> tiles) throws IOException {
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

        int west = Integer.parseInt(name.group(1)) * ReadChunks.REGION;
        int north = Integer.parseInt(name.group(2)) * ReadChunks.REGION;
        for (int i = 0; i < ReadChunks.REGION * ReadChunks.REGION; i++) {
            int position = tables.getInt(i * Integer.BYTES);
            int second = tables.getInt(REGION_TABLE_BYTES + i * Integer.BYTES);
            ChunkPos chunk = new ChunkPos(west + i % ReadChunks.REGION, north + i / ReadChunks.REGION);
            if (position == 0 || this.readChunks.contains(chunk, second)) {
                continue;
            }
            ChunkPos tile = new ChunkPos(Math.floorDiv(chunk.x(), TILE), Math.floorDiv(chunk.z(), TILE));
            tiles.computeIfAbsent(tile, pos -> new Tile(pos.x(), pos.z(), new HashMap<>())).chunks.put(chunk, second);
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
            ChunkPos pos = chunk.getKey();
            if (!this.stopped && !this.received.contains(pos) && this.store(pos, chunk.getValue().data, light)) {
                this.remember(tile, pos);
                this.chunksRead.incrementAndGet();
            }
        }

        if (!this.stopped && this.tilesDone.incrementAndGet() == this.tileCount) {
            Sunflower.LOGGER.info("Read {} saved chunks for distant terrain in {} ms", this.chunksRead.get(),
                    Duration.between(this.start, Instant.now()).toMillis());
        }
    }

    private void remember(Tile tile, ChunkPos pos) {
        int second = tile.chunks.get(pos);
        // A chunk can be saved twice in one second, and the region file can't tell which of them this was.
        if (Integer.toUnsignedLong(second) < this.start.getEpochSecond()) {
            this.readChunks.add(pos, second);
        }
    }

    private Map<ChunkPos, Saved> load(Tile tile) {
        Map<ChunkPos, Saved> chunks = new HashMap<>();
        for (Map.Entry<ChunkPos, CompoundTag> tag : this.loadTags(tile).entrySet()) {
            try {
                Saved chunk = this.parse(tag.getKey(), tag.getValue());
                if (chunk != null) {
                    chunks.put(tag.getKey(), chunk);
                } else {
                    this.remember(tile, tag.getKey());
                }
            } catch (RuntimeException failure) {
                Sunflower.LOGGER.warn("Distant terrain can't make out chunk {}", tag.getKey(), failure);
            }
        }
        return chunks;
    }

    /**
     * The server reads chunks one after another, and writes none while one is waiting to be read. So only one tile
     * waits at a time, and gives way to what the server has to write before the next one.
     */
    private Map<ChunkPos, CompoundTag> loadTags(Tile tile) {
        Map<ChunkPos, CompoundTag> tags = new HashMap<>();
        this.serverReads.lock();
        try {
            Map<ChunkPos, CompletableFuture<Optional<CompoundTag>>> reads = new HashMap<>();
            for (ChunkPos pos : tile.chunks.keySet()) {
                if (!this.stopped && !this.received.contains(pos)) {
                    reads.put(pos, this.storage.read(pos));
                }
            }
            for (Map.Entry<ChunkPos, CompletableFuture<Optional<CompoundTag>>> read : reads.entrySet()) {
                try {
                    Optional<CompoundTag> tag = this.await(read.getValue());
                    if (tag != null && tag.isPresent()) {
                        tags.put(read.getKey(), tag.get());
                    }
                } catch (ExecutionException failure) {
                    Sunflower.LOGGER.warn("Distant terrain can't read chunk {}", read.getKey(), failure);
                }
            }
            this.await(this.storage.synchronize(false));
        } catch (ExecutionException failure) {
            Sunflower.LOGGER.warn("The server can't write chunks that distant terrain waits for", failure);
        } finally {
            this.serverReads.unlock();
        }
        return tags;
    }

    /** Null once the world is being closed. */
    private <T> @Nullable T await(CompletableFuture<T> answer) throws ExecutionException {
        while (!this.stopped) {
            try {
                return answer.get(READ_POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException stillWaiting) {
                // Look whether the world is being closed.
            } catch (InterruptedException closing) {
                this.stopped = true;
            }
        }
        return null;
    }

    /** Null for a chunk that the world generator hasn't finished. */
    private @Nullable Saved parse(ChunkPos pos, CompoundTag tag) {
        CompoundTag upgraded = this.storage.upgradeChunkTag(tag, -1, this.upgradeContext,
                SharedConstants.getCurrentVersion().dataVersion().version());
        SerializableChunkData data = SerializableChunkData.parse(this.level, this.level.palettedContainerFactory(),
                upgraded);
        if (data == null || !this.isFinished(data)) {
            return null;
        }

        LevelChunkSection[] sections = new LevelChunkSection[this.level.getSectionsCount()];
        for (SerializableChunkData.SectionData section : data.sectionData()) {
            if (section.chunkSection() != null) {
                sections[this.level.getSectionIndexFromSectionY(section.y())] = section.chunkSection();
            }
        }
        return new Saved(data, new ProtoChunk(pos, UpgradeData.EMPTY, sections, new ProtoChunkTicks<>(),
                new ProtoChunkTicks<>(), this.level, this.level.palettedContainerFactory(), null));
    }

    /** A chunk from before 1.18 only counts as begun, as the world below 0 is still missing in it. */
    private boolean isFinished(SerializableChunkData data) {
        return data.chunkStatus() == ChunkStatus.FULL || data.belowZeroRetrogen() != null
                && data.belowZeroRetrogen().targetStatus().isOrAfter(ChunkStatus.SPAWN);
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

    /**
     * @param light what the chunk gets if it was saved without
     * @return whether Voxy has taken all of it
     */
    private boolean store(ChunkPos pos, SerializableChunkData chunk, @Nullable LevelLightEngine light) {
        boolean taken = true;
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
            taken &= VoxelIngestService.rawIngest(this.world, section.chunkSection(), pos.x(), section.y(), pos.z(),
                    block, sky);
        }
        return taken;
    }
}
