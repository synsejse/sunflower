package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.data.GreedyMesh;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

import static com.synsenetwork.sunflower.client.data.QuadIndices.VERTICES_PER_QUAD;

/**
 * Joins faces into the rectangles of a {@link GreedyMesh}. The caller sorts them into grids of up to 16 by 16 cells,
 * each of one plane, winding and cell size. Any thread with its own builder, whose scratch space serves one layer
 * after the other.
 */
public final class GreedyMeshBuilder {
    private static final int SIDE = GreedyMesh.MAX_SIDE;
    /** In a cell that more than one face lies in. */
    private static final int DUPLICATE = -1;
    /** The face map costs at least a word per quad of the layer, so a layer that saves fewer keeps its quads. */
    private static final int MIN_SAVED_QUADS = 8;
    /** The same for a layer that saves less than this share of its quads. */
    private static final int MAX_QUADS_PER_SAVED_QUAD = 8;
    /** More than a section has on the block grid, with its 17 planes in each of six directions. */
    private static final int INITIAL_GRIDS = 128;

    /** Of each grid its cells, row by row: 0 for none, {@link #DUPLICATE}, or the lower corner's vertex plus one. */
    private int[][] grids = new int[INITIAL_GRIDS][];
    private final BitSet usedGrids = new BitSet(INITIAL_GRIDS);
    /** A face only one of whose edges spans a block can join along that edge alone. */
    private @Nullable Map<Row, int[]> rows;

    /** The words of the BLAS quads, as {@link GreedyMesh} takes them. */
    private int[] quads;
    private int[] cells;
    /** Of the layer, before any are joined. */
    private int faceCount;
    private int quadCount;
    private int cellCount;

    /**
     * The axis along the row, the plane it lies in and the two ends of its other edge, in winding order.
     *
     * @param axis   0, 1 or 2 for x, y or z, along the row; {@code normal} the same for the plane's normal
     * @param step   the width of a cell along the row in blocks: 1 in sections, the voxel width in distant terrain
     * @param group  which run of {@link GreedyMesh#MAX_SIDE} cells along the row it is, 0 within a section
     */
    public record Row(int axis, int normal, float plane, float from, float to, int step, int group) {
    }

    /** Keep ordinary scratch space in the section pool. Drop oversized or unfinished builds. */
    boolean fitsSection(int maxFaces) {
        return this.grids.length <= INITIAL_GRIDS && (this.quads == null || this.quads.length <= maxFaces)
                && this.usedGrids.isEmpty() && (this.rows == null || this.rows.isEmpty());
    }

    /** HashMap iteration depends on capacity. A previous section's rows must not set the order of this one's faces. */
    void beginSection() {
        this.rows = null;
    }

    /** Starts a layer of so many faces. {@code false} if it is too small to save anything or too large for the map. */
    public boolean begin(int faceCount) {
        if (faceCount <= MIN_SAVED_QUADS || faceCount > GreedyMesh.MAX_WORDS / 2) {
            return false;
        }

        if (this.quads == null || this.quads.length < faceCount) {
            this.quads = new int[faceCount];
            this.cells = new int[faceCount];
        }
        this.faceCount = faceCount;
        this.quadCount = 0;
        this.cellCount = 0;
        return true;
    }

    /** Adds a face that lies in no grid, with vanilla's own two triangles. */
    public void single(int quad) {
        this.quads[this.quadCount++] = quad << GreedyMesh.FIRST_SHIFT;
    }

    /**
     * Adds a face to a cell of a grid.
     *
     * @param grid   any number that all faces of one plane, winding and cell size share, counted from 0
     * @param corner which of the quad's vertices is at the cell's lower corner. The vertex after it is the next along
     *               x, the one before it the next along y.
     */
    public void place(int grid, int x, int y, int quad, int corner) {
        if (grid >= this.grids.length) {
            this.grids = Arrays.copyOf(this.grids, Math.max(grid + 1, this.grids.length * 2));
        }
        this.usedGrids.set(grid);
        if (this.grids[grid] == null) {
            this.grids[grid] = new int[SIDE * SIDE];
        }

        this.put(this.grids[grid], y * SIDE + x, quad, corner);
    }

    /** The vertex after the corner must lie one step further along the row. */
    public void place(Row row, int x, int quad, int corner) {
        if (this.rows == null) {
            this.rows = new HashMap<>();
        }
        this.put(this.rows.computeIfAbsent(row, ignored -> new int[SIDE]), x, quad, corner);
    }

    private void put(int[] faces, int cell, int quad, int corner) {
        if (faces[cell] == 0) {
            faces[cell] = quad * VERTICES_PER_QUAD + corner + 1;
            return;
        }

        // Faces that lie in each other stay as they are, the first one too.
        if (faces[cell] != DUPLICATE) {
            this.single((faces[cell] - 1) / VERTICES_PER_QUAD);
            faces[cell] = DUPLICATE;
        }
        this.single(quad);
    }

    /** The layer's mesh, or {@code null} if joining saves too little, and the layer keeps the shared quad indices. */
    public @Nullable GreedyMesh finish() {
        for (int i = this.usedGrids.nextSetBit(0); i >= 0; i = this.usedGrids.nextSetBit(i + 1)) {
            this.join(this.grids[i]);
        }
        this.usedGrids.clear();

        if (this.rows != null) {
            for (int[] row : this.rows.values()) {
                this.join(row);
            }
            this.rows.clear();
        }

        int saved = this.faceCount - this.quadCount;
        if (saved < MIN_SAVED_QUADS || saved * MAX_QUADS_PER_SAVED_QUAD < this.faceCount) {
            return null;
        }
        return new GreedyMesh(this.quads, this.quadCount, this.cells, this.cellCount, this.faceCount);
    }

    /** Lets each rectangle grow along its row first, and then by whole rows. Takes the cells out of the grid. */
    private void join(int[] grid) {
        for (int cell = 0; cell < grid.length; cell++) {
            if (grid[cell] <= 0) {
                grid[cell] = 0;
                continue;
            }

            int width = 1;
            while (cell % SIDE + width < SIDE && grid[cell + width] > 0) {
                width++;
            }
            int height = 1;
            while (cell + height * SIDE < grid.length && this.isFull(grid, cell + height * SIDE, width)) {
                height++;
            }

            if (width * height == 1) {
                this.single((grid[cell] - 1) / VERTICES_PER_QUAD);
                grid[cell] = 0;
                continue;
            }

            this.quads[this.quadCount++] =
                    this.cellCount << GreedyMesh.FIRST_SHIFT | (height - 1) << GreedyMesh.SIDE_BITS | (width - 1);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int member = cell + y * SIDE + x;
                    this.cells[this.cellCount++] = grid[member] - 1;
                    grid[member] = 0;
                }
            }
        }
    }

    private boolean isFull(int[] grid, int start, int width) {
        for (int x = 0; x < width; x++) {
            if (grid[start + x] <= 0) {
                return false;
            }
        }
        return true;
    }
}
