package com.synsenetwork.sunflower.client.scene.light;

import com.synsenetwork.sunflower.client.data.LightGridWords;
import com.synsenetwork.sunflower.client.scene.light.BlockEmitters.Emitter;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.core.BlockPos;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.synsenetwork.sunflower.client.data.LightGridWords.CELLS_X;
import static com.synsenetwork.sunflower.client.data.LightGridWords.CELLS_Y;
import static com.synsenetwork.sunflower.client.data.LightGridWords.CELLS_Z;
import static com.synsenetwork.sunflower.client.data.LightGridWords.CELL_BLOCKS;
import static com.synsenetwork.sunflower.client.data.LightGridWords.CELL_COUNT;

/**
 * Lays the emitters around the camera out for {@code light_grid.slang}, off the render thread.
 * One worker at a time reuses the scratch of an open world.
 *
 * <p>Emitters are grouped into clusters of 4x4x4 blocks. Each grid cell of 8x8x8 blocks lists every cluster that
 * reaches into it, with a probability that follows the light it may give there. The list is an alias table, so drawing
 * a light costs the same for one torch as for a lake of lava, and no light is ever left out. A cell that only one
 * cluster reaches needs no table: it holds that cluster's word in place of the offset of its list.
 */
public final class LightGridBuilder {
    private static final int CLUSTER_BLOCKS = 4;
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

    /** A grid and what the shaders get to read of it, to be copied to a buffer as it is. */
    record Upload(Grid grid, int[] words, int wordCount) {
    }

    /**
     * @param keys  {@link LightGridWords#blockKey} of every emitter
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

    /** Coordinates count clusters from the grid origin. */
    private record Cluster(int x, int y, int z, float power, float range, int firstEmitter, int emitterCount) {
    }

    private record PlacedEmitter(int blockX, int blockY, int blockZ, Emitter emitter) {
    }

    /** Reused by one worker at a time. Entries stay in cluster order for the same draws after a rebuild. */
    private static final class Cell {
        private static final int INITIAL_CAPACITY = 4;
        private int[] clusters = new int[INITIAL_CAPACITY];
        private float[] weights = new float[INITIAL_CAPACITY];
        private int count;

        void add(int cluster, float weight) {
            if (this.count == this.clusters.length) {
                this.clusters = Arrays.copyOf(this.clusters, this.count * 2);
                this.weights = Arrays.copyOf(this.weights, this.count * 2);
            }
            this.clusters[this.count] = cluster;
            this.weights[this.count++] = weight;
        }
    }

    private int[] indices = new int[0];
    private final Cell[] cells = new Cell[CELL_COUNT];
    private final LightGridWords words = new LightGridWords();
    private float[] thresholds = new float[0];
    private int[] aliases = new int[0];
    private int[] queue = new int[0];

    /** Any worker. The render thread copies the words before handing the builder to the next worker. */
    Upload build(BlockPos origin, List<Section> sections, @Nullable Grid previous) {
        List<PlacedEmitter> emitters = new ArrayList<>();
        List<Cluster> clusters = this.group(origin, sections, emitters);
        for (int i = 0; i < clusters.size(); i++) {
            this.place(clusters.get(i), i);
        }

        int entryCount = 0;
        int largest = 0;
        for (Cell cell : this.cells) {
            if (cell != null && cell.count > 1) {
                entryCount += cell.count;
                largest = Math.max(largest, cell.count);
            }
        }
        if (largest > this.thresholds.length) {
            this.thresholds = new float[largest];
            this.aliases = new int[largest];
            this.queue = new int[largest];
        }

        LightGridWords words = this.words;
        words.begin(entryCount, clusters.size(), emitters.size());
        for (int i = 0; i < clusters.size(); i++) {
            words.writeCluster(i, clusters.get(i).firstEmitter, clusters.get(i).emitterCount);
        }

        int firstEntry = 0;
        for (int i = 0; i < CELL_COUNT; i++) {
            Cell cell = this.cells[i];
            int count = cell == null ? 0 : cell.count;
            if (count == 1) {
                words.writeCell(i, cell.clusters[0]);
            } else {
                words.writeCell(i, firstEntry, count);
            }
            if (count > 1) {
                this.writeAliasTable(firstEntry, cell, clusters);
                firstEntry += count;
            }
            if (cell != null) {
                cell.count = 0;
            }
        }

        IntSet keys = new IntOpenHashSet(emitters.size());
        for (int i = 0; i < emitters.size(); i++) {
            PlacedEmitter placed = emitters.get(i);
            BlockPos block = origin.offset(placed.blockX, placed.blockY, placed.blockZ);
            int key = LightGridWords.blockKey(block);
            keys.add(key);
            // Not what only came into reach because the grid moved.
            boolean isNew = previous != null && previous.covers(block) && !previous.keys.contains(key);

            Emitter emitter = placed.emitter;
            words.writeEmitter(i, key, (float) (placed.blockX + emitter.offset().x),
                    (float) (placed.blockY + emitter.offset().y), (float) (placed.blockZ + emitter.offset().z),
                    emitter.radius(), emitter.radiance(), emitter.range(), emitter.haze(), isNew);
        }
        return new Upload(new Grid(origin, emitters.size(), keys), words.words(), words.wordCount());
    }

    /** Sorts all emitters within the grid by cluster into {@code sorted}. */
    private List<Cluster> group(BlockPos origin, List<Section> sections, List<PlacedEmitter> sorted) {
        List<List<PlacedEmitter>> byCluster = new ArrayList<>();
        if (this.indices.length == 0) {
            this.indices = new int[CLUSTERS_X * CLUSTERS_Y * CLUSTERS_Z];
        } else {
            Arrays.fill(this.indices, 0);
        }
        for (Section section : sections) {
            for (int i = 0; i < section.blocks.size(); i++) {
                BlockPos block = section.blocks.get(i);
                int x = section.origin.getX() + block.getX() - origin.getX();
                int y = section.origin.getY() + block.getY() - origin.getY();
                int z = section.origin.getZ() + block.getZ() - origin.getZ();
                int cluster = Math.floorDiv(x, CLUSTER_BLOCKS) + CLUSTERS_X
                        * (Math.floorDiv(y, CLUSTER_BLOCKS) + CLUSTERS_Y * Math.floorDiv(z, CLUSTER_BLOCKS));
                if (x < 0 || y < 0 || z < 0 || x >= CELLS_X * CELL_BLOCKS || y >= CELLS_Y * CELL_BLOCKS
                        || z >= CELLS_Z * CELL_BLOCKS) {
                    continue;
                }

                if (this.indices[cluster] == 0) {
                    byCluster.add(new ArrayList<>());
                    this.indices[cluster] = byCluster.size();
                }
                byCluster.get(this.indices[cluster] - 1).add(new PlacedEmitter(x, y, z, section.emitters.get(i)));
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
    private void place(Cluster cluster, int index) {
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

                    int cell = x + CELLS_X * (y + CELLS_Y * z);
                    if (this.cells[cell] == null) {
                        this.cells[cell] = new Cell();
                    }
                    float weight = cluster.power / (dx * dx + dy * dy + dz * dz + MIN_DISTANCE_SQUARED);
                    this.cells[cell].add(index, weight);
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
    private void writeAliasTable(int firstEntry, Cell cell, List<Cluster> clusters) {
        int count = cell.count;
        double total = 0;
        for (int i = 0; i < count; i++) {
            total += cell.weights[i];
        }

        int small = 0;
        int large = count;
        for (int i = 0; i < count; i++) {
            this.thresholds[i] = (float) (cell.weights[i] * count / total);
            this.aliases[i] = i;
            this.queue[this.thresholds[i] < 1 ? small++ : --large] = i;
        }
        while (small > 0 && large < count) {
            int below = this.queue[--small];
            int above = this.queue[large];
            this.aliases[below] = above;
            this.thresholds[above] -= 1 - this.thresholds[below];
            if (this.thresholds[above] < 1) {
                large++;
                this.queue[small++] = above;
            }
        }
        // Whatever rounding errors left over would have a threshold of 1.
        while (small > 0) {
            this.thresholds[this.queue[--small]] = 1;
        }

        for (int i = 0; i < count; i++) {
            int cluster = cell.clusters[i];
            double probability = cell.weights[i] / total / clusters.get(cluster).emitterCount;
            this.words.writeEntry(
                    firstEntry + i, cluster, this.aliases[i], this.thresholds[i], (float) probability);
        }
    }
}
