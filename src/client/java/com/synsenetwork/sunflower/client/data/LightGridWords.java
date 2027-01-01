package com.synsenetwork.sunflower.client.data;

import net.minecraft.core.BlockPos;
import org.joml.Vector3fc;

import java.util.Arrays;

/**
 * The buffer of {@code light_grid.slang}, where each number is mirrored, as it is laid out on the CPU. Five header
 * words say where everything after the cells begins, and how large the hash table is:
 *
 * <ul>
 * <li>cells, in the order x, y, z: where the cell's entries begin and how many it has. If only one cluster reaches it,
 * that cluster's word takes the place of the former.
 * <li>entries, the alias tables of the cells
 * <li>clusters: the first emitter of each and how many it has
 * <li>emitters
 * <li>an open-addressing hash table from blocks to emitters, at most half full
 * </ul>
 *
 * Reused for the next grid, as most of it stays as large as it was.
 */
public final class LightGridWords {
    public static final int CELL_BLOCKS = 8;
    public static final int CELLS_X = 32;
    public static final int CELLS_Y = 16;
    public static final int CELLS_Z = 32;
    public static final int CELL_COUNT = CELLS_X * CELLS_Y * CELLS_Z;
    public static final int HEADER_WORDS = 8;

    private static final int CELL_WORDS = 2;
    private static final int ENTRY_WORDS = 3;
    private static final int EMITTER_WORDS = 12;
    private static final int TABLE_WORDS = 2;
    private static final int CLUSTER_COUNT_BITS = 8;
    /** An entry holds the index of its alias within the cell's list above that of its cluster. */
    private static final int ENTRY_CLUSTER_BITS = 20;
    private static final int MIN_TABLE_BITS = 4;
    private static final int HASH_MULTIPLIER = 0x9E3779B1;

    private int[] words = new int[0];
    private int wordCount;
    private int entriesOffset;
    private int clustersOffset;
    private int emittersOffset;
    private int tableOffset;
    private int tableBits;

    /**
     * What the shaders know a block by. Eight bits cover the grid's height and leave bit 30 for held and entity lights,
     * and bit 31 for RTXDI.
     */
    public static int blockKey(BlockPos block) {
        return block.getX() & 0x7FF | (block.getZ() & 0x7FF) << 11 | (block.getY() & 0xFF) << 22;
    }

    /** Lays out a new grid, of which everything still has to be written. */
    public void begin(int entryCount, int clusterCount, int emitterCount) {
        this.tableBits = Math.max(MIN_TABLE_BITS, 33 - Integer.numberOfLeadingZeros(emitterCount));
        this.entriesOffset = HEADER_WORDS + CELL_COUNT * CELL_WORDS;
        this.clustersOffset = this.entriesOffset + entryCount * ENTRY_WORDS;
        this.emittersOffset = this.clustersOffset + clusterCount;
        this.tableOffset = this.emittersOffset + emitterCount * EMITTER_WORDS;
        this.wordCount = this.tableOffset + (TABLE_WORDS << this.tableBits);
        if (this.wordCount > this.words.length) {
            this.words = new int[Integer.highestOneBit(this.wordCount - 1) * 2];
        }

        Arrays.fill(this.words, this.tableOffset, this.wordCount, 0);
        this.words[0] = this.entriesOffset;
        this.words[1] = this.clustersOffset;
        this.words[2] = this.emittersOffset;
        this.words[3] = this.tableOffset;
        this.words[4] = this.tableBits;
    }

    /** A cell with its own alias table, or none of either without any clusters. */
    public void writeCell(int cell, int firstEntry, int entryCount) {
        this.words[HEADER_WORDS + cell * CELL_WORDS] = firstEntry;
        this.words[HEADER_WORDS + cell * CELL_WORDS + 1] = entryCount;
    }

    /** A cell that only this cluster reaches, which has to be written already. */
    public void writeCell(int cell, int onlyCluster) {
        this.writeCell(cell, this.words[this.clustersOffset + onlyCluster], 1);
    }

    /**
     * @param alias       the entry of the same cell to take instead of this one with the rest of {@code threshold}
     * @param threshold   how likely it is kept once it is drawn
     * @param probability of drawing any one emitter of the cluster
     */
    public void writeEntry(int entry, int cluster, int alias, float threshold, float probability) {
        int offset = this.entriesOffset + entry * ENTRY_WORDS;
        this.words[offset] = alias << ENTRY_CLUSTER_BITS | cluster;
        this.put(offset + 1, threshold);
        this.put(offset + 2, probability);
    }

    public void writeCluster(int cluster, int firstEmitter, int emitterCount) {
        this.words[this.clustersOffset + cluster] = firstEmitter << CLUSTER_COUNT_BITS | emitterCount;
    }

    /**
     * @param key   {@link #blockKey} of its block
     * @param x     from the corner of the grid
     * @param haze  light in the air right at it
     * @param isNew whether the last grid should have had it, but didn't
     */
    public void writeEmitter(int emitter, int key, float x, float y, float z, float radius, Vector3fc radiance,
                             float range, Vector3fc haze, boolean isNew) {
        int offset = this.emittersOffset + emitter * EMITTER_WORDS;
        this.put(offset, x);
        this.put(offset + 1, y);
        this.put(offset + 2, z);
        this.put(offset + 3, radius);
        this.put(offset + 4, radiance);
        this.put(offset + 7, range);
        this.put(offset + 8, haze);
        this.words[offset + 11] = isNew ? 1 : 0;

        int slot = key * HASH_MULTIPLIER >>> 32 - this.tableBits;
        while (this.words[this.tableOffset + slot * TABLE_WORDS + 1] != 0) {
            slot = slot + 1 & (1 << this.tableBits) - 1;
        }
        this.words[this.tableOffset + slot * TABLE_WORDS] = key;
        this.words[this.tableOffset + slot * TABLE_WORDS + 1] = emitter + 1;
    }

    private void put(int offset, Vector3fc value) {
        this.put(offset, value.x());
        this.put(offset + 1, value.y());
        this.put(offset + 2, value.z());
    }

    private void put(int offset, float value) {
        this.words[offset] = Float.floatToRawIntBits(value);
    }

    /** All of the grid, in the first {@link #wordCount} of them. */
    public int[] words() {
        return this.words;
    }

    public int wordCount() {
        return this.wordCount;
    }
}
