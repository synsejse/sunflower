package com.synsenetwork.sunflower.client.scene.distant;

import net.minecraft.world.level.ChunkPos;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

/**
 * Which chunks of a save {@link SavedChunks} has read, each by the second in which it had been saved, as region files
 * tell too. A chunk with another second in its region file is another one by now, whether the game has saved it since
 * or the player has gone back to a backup. Any thread may use it.
 */
final class ReadChunks {
    /** Width of a region in chunks. */
    static final int REGION = 32;
    private static final int REGION_CHUNKS = REGION * REGION;
    /** Position of a region in regions, followed by the seconds of its chunks, 0 for none. */
    private static final int REGION_BYTES = (2 + REGION_CHUNKS) * Integer.BYTES;

    private final Path file;
    /** By the position of their region. */
    private final Map<ChunkPos, int[]> seconds = new HashMap<>();
    private boolean changed;

    /** Begins with what the file holds, if there is one. */
    ReadChunks(Path file) throws IOException {
        this.file = file;
        if (!Files.exists(file)) {
            return;
        }

        ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(file));
        while (bytes.remaining() >= REGION_BYTES) {
            ChunkPos region = new ChunkPos(bytes.getInt(), bytes.getInt());
            int[] chunks = new int[REGION_CHUNKS];
            bytes.asIntBuffer().get(chunks);
            bytes.position(bytes.position() + REGION_CHUNKS * Integer.BYTES);
            this.seconds.put(region, chunks);
        }
    }

    synchronized boolean contains(ChunkPos chunk, int second) {
        int[] region = this.seconds.get(this.regionOf(chunk));
        return region != null && region[this.index(chunk)] == this.known(second);
    }

    synchronized void add(ChunkPos chunk, int second) {
        this.seconds.computeIfAbsent(this.regionOf(chunk), ignored -> new int[REGION_CHUNKS])[this.index(chunk)]
                = this.known(second);
        this.changed = true;
    }

    /** Some map editors leave the second at 0, which stands for chunks that nobody has read. */
    private int known(int second) {
        return second == 0 ? 1 : second;
    }

    synchronized void save() throws IOException {
        if (!this.changed) {
            return;
        }

        ByteBuffer bytes = ByteBuffer.allocate(this.seconds.size() * REGION_BYTES);
        for (Map.Entry<ChunkPos, int[]> region : this.seconds.entrySet()) {
            bytes.putInt(region.getKey().x()).putInt(region.getKey().z());
            bytes.asIntBuffer().put(region.getValue());
            bytes.position(bytes.position() + REGION_CHUNKS * Integer.BYTES);
        }
        // Voxy can be told to keep its own files elsewhere.
        Files.createDirectories(this.file.getParent());
        Path unfinished = Files.createTempFile(this.file.getParent(), "sunflower", ".tmp");
        try {
            Files.write(unfinished, bytes.array());
            Files.move(unfinished, this.file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(unfinished);
        }
        this.changed = false;
    }

    private ChunkPos regionOf(ChunkPos chunk) {
        return new ChunkPos(Math.floorDiv(chunk.x(), REGION), Math.floorDiv(chunk.z(), REGION));
    }

    private int index(ChunkPos chunk) {
        return Math.floorMod(chunk.x(), REGION) + Math.floorMod(chunk.z(), REGION) * REGION;
    }
}
