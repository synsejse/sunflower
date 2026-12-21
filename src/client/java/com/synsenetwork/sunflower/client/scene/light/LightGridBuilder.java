package com.synsenetwork.sunflower.client.scene.light;

import com.synsenetwork.sunflower.client.scene.light.BlockEmitters.Emitter;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.core.BlockPos;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Lays the emitters around the camera out for {@code light_grid.slang}, off the render thread and for one grid each.
 *
 * <p>Emitters are grouped into clusters of 4x4x4 blocks. Each grid cell of 8x8x8 blocks lists every cluster that
 * reaches into it, with a probability that follows the light it may give there. The list is an alias table, so drawing
 * a light costs the same for one torch as for a lake of lava, and no light is ever left out. A cell that only one
 * cluster reaches needs no table: it holds that cluster's word in place of the offset of its list.
 */
public final class LightGridBuilder {
    // All mirrored in light_grid.slang.
    static final int CELL_BLOCKS = 8;
    static final int CELLS_X = 32;
    static final int CELLS_Y = 16;
    static final int CELLS_Z = 32;
    static final int HEADER_WORDS = 8;
    private static final int CELL_WORDS = 2;
    private static final int ENTRY_WORDS = 3;
    private static final int EMITTER_WORDS = 12;
    private static final int TABLE_WORDS = 2;
    private static final int CLUSTER_BLOCKS = 4;
    private static final int CLUSTER_COUNT_BITS = 8;
    /** An entry holds the index of its alias within the cell's list above that of its cluster. */
    private static final int ENTRY_CLUSTER_BITS = 20;
    private static final int HASH_MULTIPLIER = 0x9E3779B1;

    private static final int CLUSTERS_X = CELLS_X * CELL_BLOCKS / CLUSTER_BLOCKS;
    private static final int CLUSTERS_Y = CELLS_Y * CELL_BLOCKS / CLUSTER_BLOCKS;
    private static final int CLUSTERS_Z = CELLS_Z * CELL_BLOCKS / CLUSTER_BLOCKS;
    /**
     * Softens the inverse square in probabilities: a light is anywhere in its cluster, a surface anywhere in the cell.
     */
    private static final float MIN_DISTANCE_SQUARED = 16;

    /** The emitters of one chunk section, with their blocks relative to its corner. Never changes. */
    record Section(BlockPos origin, List<BlockPos> blocks, List<Emitter> emitters) {
    }

    /** A grid and the words of {@code light_grid.slang} that hold it, to be copied to a buffer as they are. */
    record Upload(Grid grid, int[] words) {
    }

    /**
     * @param keys  {@link #blockKey} of every emitter
     */
    record Grid(BlockPos origin, int emitterCount, IntSet keys) {
        /** Whether a block is one that this grid would have had an emitter for. */
        boolean covers(BlockPos block) {
            BlockPos offset = block.subtract(this.origin);
            return offset.getX() >= 0 && offset.getX() < CELLS_X * CELL_BLOCKS
                    && offset.getY() >= 0 && offset.getY() < CELLS_Y * CELL_BLOCKS
                    && offset.getZ() >= 0 && offset.getZ() < CELLS_Z * CELL_BLOCKS;
        }
    }

    /** @param cell where it is, counted in clusters */
    private record Cluster(int x, int y, int z, float power, float range, int firstEmitter, int emitterCount) {
    }

    private record PlacedEmitter(int blockX, int blockY, int blockZ, Emitter emitter) {
    }

    private interface Reach {
        void accept(int cell, float weight);
    }

    private final BlockPos origin;
    private final List<Section> sections;
    private final @Nullable Grid previous;
    // Scratch of the alias tables, as long as the cell with the most emitters needs.
    private float[] thresholds;
    private int[] aliases;
    private int[] queue;

    /**
     * @param origin   the corner of the grid with the smallest coordinates
     * @param previous the grid that this one replaces, to tell which emitters are new, or {@code null} for none
     */
    LightGridBuilder(BlockPos origin, List<Section> sections, @Nullable Grid previous) {
        this.origin = origin;
        this.sections = sections;
        this.previous = previous;
    }

    /** The camera block for radiance_cache.slang, with all ten bits of height. */
    public static int packedBlock(BlockPos block) {
        return block.getX() & 0x7FF | (block.getZ() & 0x7FF) << 11 | (block.getY() & 0x3FF) << 22;
    }

    /** As in light_grid.slang. Nine bits cover the grid's height and leave bit 31 for held and entity lights. */
    public static int blockKey(BlockPos block) {
        return packedBlock(block) & Integer.MAX_VALUE;
    }

    Upload build() {
        List<PlacedEmitter> emitters = new ArrayList<>();
        List<Cluster> clusters = this.group(emitters);

        // Counted first, so that all lists fit into one array without gaps.
        int cellCount = CELLS_X * CELLS_Y * CELLS_Z;
        int[] counts = new int[cellCount];
        for (Cluster cluster : clusters) {
            this.forEachCell(cluster, (cell, weight) -> counts[cell]++);
        }
        int singleClusters = 0;
        int[] firstEntries = new int[cellCount + 1];
        for (int cell = 0; cell < cellCount; cell++) {
            if (counts[cell] == 1) {
                singleClusters++;
            }
            firstEntries[cell + 1] = firstEntries[cell] + counts[cell];
        }
        int entryCount = firstEntries[cellCount];
        int[] entryClusters = new int[entryCount];
        float[] entryWeights = new float[entryCount];
        int[] next = Arrays.copyOf(firstEntries, cellCount);
        for (int i = 0; i < clusters.size(); i++) {
            int index = i;
            this.forEachCell(clusters.get(i), (cell, weight) -> {
                entryClusters[next[cell]] = index;
                entryWeights[next[cell]++] = weight;
            });
        }

        int tableBits = Math.max(4, 33 - Integer.numberOfLeadingZeros(emitters.size()));
        int cellsOffset = HEADER_WORDS;
        int entriesOffset = cellsOffset + cellCount * CELL_WORDS;
        int clustersOffset = entriesOffset + (entryCount - singleClusters) * ENTRY_WORDS;
        int emittersOffset = clustersOffset + clusters.size();
        int tableOffset = emittersOffset + emitters.size() * EMITTER_WORDS;
        int[] words = new int[tableOffset + (TABLE_WORDS << tableBits)];
        words[0] = entriesOffset;
        words[1] = clustersOffset;
        words[2] = emittersOffset;
        words[3] = tableOffset;
        words[4] = tableBits;

        int largest = Arrays.stream(counts).max().orElse(0);
        this.thresholds = new float[largest];
        this.aliases = new int[largest];
        this.queue = new int[largest];
        for (int i = 0; i < clusters.size(); i++) {
            Cluster cluster = clusters.get(i);
            words[clustersOffset + i] = cluster.firstEmitter << CLUSTER_COUNT_BITS | cluster.emitterCount;
        }
        int written = 0;
        for (int cell = 0; cell < cellCount; cell++) {
            int first = firstEntries[cell];
            int count = counts[cell];
            int offset = cellsOffset + cell * CELL_WORDS;
            words[offset + 1] = count;
            if (count == 1) {
                // LightCell in light_grid.slang reads this cluster directly, without an alias table.
                words[offset] = words[clustersOffset + entryClusters[first]];
                continue;
            }

            words[offset] = written;
            this.writeAliasTable(words, entriesOffset + written * ENTRY_WORDS, first, count, entryClusters,
                    entryWeights, clusters);
            written += count;
        }
        IntSet keys = new IntOpenHashSet(emitters.size());
        for (int i = 0; i < emitters.size(); i++) {
            PlacedEmitter placed = emitters.get(i);
            BlockPos block = this.origin.offset(placed.blockX, placed.blockY, placed.blockZ);
            int key = blockKey(block);
            keys.add(key);
            // Not what only came into reach because the grid moved.
            boolean isNew = this.previous != null && this.previous.covers(block) && !this.previous.keys.contains(key);

            this.writeEmitter(words, emittersOffset + i * EMITTER_WORDS, placed, isNew);
            this.writeTableSlot(words, tableOffset, tableBits, key, i);
        }
        return new Upload(new Grid(this.origin, emitters.size(), keys), words);
    }

    /** Sorts all emitters within the grid by cluster into {@code sorted}. */
    private List<Cluster> group(List<PlacedEmitter> sorted) {
        List<List<PlacedEmitter>> byCluster = new ArrayList<>();
        int[] indices = new int[CLUSTERS_X * CLUSTERS_Y * CLUSTERS_Z];
        for (Section section : this.sections) {
            for (int i = 0; i < section.blocks.size(); i++) {
                BlockPos block = section.blocks.get(i);
                int x = section.origin.getX() + block.getX() - this.origin.getX();
                int y = section.origin.getY() + block.getY() - this.origin.getY();
                int z = section.origin.getZ() + block.getZ() - this.origin.getZ();
                int cluster = Math.floorDiv(x, CLUSTER_BLOCKS) + CLUSTERS_X
                        * (Math.floorDiv(y, CLUSTER_BLOCKS) + CLUSTERS_Y * Math.floorDiv(z, CLUSTER_BLOCKS));
                if (x < 0 || y < 0 || z < 0 || x >= CELLS_X * CELL_BLOCKS || y >= CELLS_Y * CELL_BLOCKS
                        || z >= CELLS_Z * CELL_BLOCKS) {
                    continue;
                }

                if (indices[cluster] == 0) {
                    byCluster.add(new ArrayList<>());
                    indices[cluster] = byCluster.size();
                }
                byCluster.get(indices[cluster] - 1).add(new PlacedEmitter(x, y, z, section.emitters.get(i)));
            }
        }

        List<Cluster> clusters = new ArrayList<>(byCluster.size());
        for (List<PlacedEmitter> members : byCluster) {
            PlacedEmitter first = members.getFirst();
            float power = 0;
            float range = 0;
            for (PlacedEmitter member : members) {
                Vector3fc radiance = member.emitter.radiance();
                power += radiance.x() + radiance.y() + radiance.z();
                range = Math.max(range, member.emitter.range());
            }

            clusters.add(new Cluster(first.blockX / CLUSTER_BLOCKS, first.blockY / CLUSTER_BLOCKS,
                    first.blockZ / CLUSTER_BLOCKS, power, range, sorted.size(), members.size()));
            sorted.addAll(members);
        }
        return clusters;
    }

    /** Visits all cells with a point in range of the cluster, and how likely each one should draw it. */
    private void forEachCell(Cluster cluster, Reach reach) {
        int lowX = cluster.x * CLUSTER_BLOCKS;
        int lowY = cluster.y * CLUSTER_BLOCKS;
        int lowZ = cluster.z * CLUSTER_BLOCKS;
        int firstX = this.cell(lowX - cluster.range, CELLS_X);
        int firstY = this.cell(lowY - cluster.range, CELLS_Y);
        int lastX = this.cell(lowX + CLUSTER_BLOCKS + cluster.range, CELLS_X);
        int lastY = this.cell(lowY + CLUSTER_BLOCKS + cluster.range, CELLS_Y);
        int lastZ = this.cell(lowZ + CLUSTER_BLOCKS + cluster.range, CELLS_Z);

        for (int z = this.cell(lowZ - cluster.range, CELLS_Z); z <= lastZ; z++) {
            for (int y = firstY; y <= lastY; y++) {
                for (int x = firstX; x <= lastX; x++) {
                    float dx = Math.abs(x * CELL_BLOCKS + CELL_BLOCKS / 2 - lowX - CLUSTER_BLOCKS / 2);
                    float dy = Math.abs(y * CELL_BLOCKS + CELL_BLOCKS / 2 - lowY - CLUSTER_BLOCKS / 2);
                    float dz = Math.abs(z * CELL_BLOCKS + CELL_BLOCKS / 2 - lowZ - CLUSTER_BLOCKS / 2);
                    float extent = (CELL_BLOCKS + CLUSTER_BLOCKS) / 2f;
                    float gapX = Math.max(dx - extent, 0);
                    float gapY = Math.max(dy - extent, 0);
                    float gapZ = Math.max(dz - extent, 0);
                    if (gapX * gapX + gapY * gapY + gapZ * gapZ >= cluster.range * cluster.range) {
                        continue;
                    }

                    reach.accept(x + CELLS_X * (y + CELLS_Y * z),
                            cluster.power / (dx * dx + dy * dy + dz * dz + MIN_DISTANCE_SQUARED));
                }
            }
        }
    }

    private int cell(float block, int count) {
        return Math.clamp((int) Math.floor(block / CELL_BLOCKS), 0, count - 1);
    }

    /**
     * Vose's alias method: a uniformly drawn entry is kept with its threshold's probability, and else replaced by its
     * alias. The last word is the probability of drawing any one emitter of the cluster.
     */
    private void writeAliasTable(int[] words, int entriesOffset, int first, int count, int[] entryClusters,
                                 float[] weights, List<Cluster> clusters) {
        if (count == 0) {
            return;
        }

        double total = 0;
        for (int i = 0; i < count; i++) {
            total += weights[first + i];
        }

        int small = 0;
        int large = count;
        for (int i = 0; i < count; i++) {
            thresholds[i] = (float) (weights[first + i] * count / total);
            aliases[i] = i;
            queue[thresholds[i] < 1 ? small++ : --large] = i;
        }
        while (small > 0 && large < count) {
            int below = queue[--small];
            int above = queue[large];
            aliases[below] = above;
            thresholds[above] -= 1 - thresholds[below];
            if (thresholds[above] < 1) {
                large++;
                queue[small++] = above;
            }
        }
        // Whatever rounding errors left over would have a threshold of 1.
        while (small > 0) {
            thresholds[queue[--small]] = 1;
        }

        for (int i = 0; i < count; i++) {
            int entry = entriesOffset + i * ENTRY_WORDS;
            int cluster = entryClusters[first + i];
            double probability = weights[first + i] / total / clusters.get(cluster).emitterCount;
            words[entry] = aliases[i] << ENTRY_CLUSTER_BITS | cluster;
            words[entry + 1] = Float.floatToRawIntBits(thresholds[i]);
            words[entry + 2] = Float.floatToRawIntBits((float) probability);
        }
    }

    private void writeEmitter(int[] words, int offset, PlacedEmitter placed, boolean isNew) {
        Emitter emitter = placed.emitter;
        words[offset] = Float.floatToRawIntBits((float) (placed.blockX + emitter.offset().x));
        words[offset + 1] = Float.floatToRawIntBits((float) (placed.blockY + emitter.offset().y));
        words[offset + 2] = Float.floatToRawIntBits((float) (placed.blockZ + emitter.offset().z));
        words[offset + 3] = Float.floatToRawIntBits(emitter.radius());
        words[offset + 4] = Float.floatToRawIntBits(emitter.radiance().x());
        words[offset + 5] = Float.floatToRawIntBits(emitter.radiance().y());
        words[offset + 6] = Float.floatToRawIntBits(emitter.radiance().z());
        words[offset + 7] = Float.floatToRawIntBits(emitter.range());
        words[offset + 8] = Float.floatToRawIntBits(emitter.haze().x());
        words[offset + 9] = Float.floatToRawIntBits(emitter.haze().y());
        words[offset + 10] = Float.floatToRawIntBits(emitter.haze().z());
        words[offset + 11] = isNew ? 1 : 0;
    }

    /** An open-addressing hash table from block to emitter, at most half full. */
    private void writeTableSlot(int[] words, int tableOffset, int tableBits, int key, int index) {
        int slot = key * HASH_MULTIPLIER >>> 32 - tableBits;
        while (words[tableOffset + slot * TABLE_WORDS + 1] != 0) {
            slot = slot + 1 & (1 << tableBits) - 1;
        }

        words[tableOffset + slot * TABLE_WORDS] = key;
        words[tableOffset + slot * TABLE_WORDS + 1] = index + 1;
    }
}
