package com.synsenetwork.sunflower.client.scene.distant;

import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * Reader-thread snapshot of one tile or a single row of voxels across one of its edges.
 * X and Z start on the chosen mip's grid, including at negative world coordinates.
 */
final class VoxyGrid {
    static final int SECTION = 32;

    private final int bottom;
    private final int height;
    private final long[] cells;
    private final boolean[] settled;
    private final int[] tops;
    private final int[] ground;
    private int width;
    private int depth;
    private int rows;
    private int step;
    private int mip;
    private boolean present;

    VoxyGrid(int bottom, int height, int columns) {
        this.bottom = bottom;
        this.height = height;
        this.cells = new long[columns * height];
        this.settled = new boolean[columns];
        this.tops = new int[columns];
        this.ground = new int[columns];
    }

    /** The step in blocks for this snapshot. */
    int step() {
        return this.step;
    }

    /** Coordinates in blocks relative to the snapshot's bottom corner. */
    long voxel(int x, int y, int z) {
        if (!this.present || y < 0 || y >= this.height) {
            return Mapper.AIR;
        }
        return this.cells[((y >> this.mip) * this.depth + (z >> this.mip)) * this.width + (x >> this.mip)];
    }

    /** Height of the highest occupied voxel's base in blocks from the bottom. -1 for an empty column. */
    int top(int x, int z) {
        return this.present ? this.tops[(z >> this.mip) * this.width + (x >> this.mip)] : -1;
    }

    /** The terrain below trees and water, in blocks from the bottom. -1 for an empty column. */
    int ground(int x, int z) {
        return this.present ? this.ground[(z >> this.mip) * this.width + (x >> this.mip)] : -1;
    }

    /** Read a rectangle, in blocks. Clear reused cells only when at least one section is present. */
    boolean read(WorldEngine world, long[] section, int x, int z, int width, int depth, int step) {
        this.step = step;
        this.width = width / step;
        this.depth = depth / step;
        this.rows = this.height / step;
        this.mip = Integer.numberOfTrailingZeros(step);
        int span = SECTION * step;
        this.present = false;

        for (int sy = Math.floorDiv(this.bottom, span); sy * span < this.bottom + this.height; sy++) {
            for (int sz = Math.floorDiv(z, span); sz * span < z + depth; sz++) {
                for (int sx = Math.floorDiv(x, span); sx * span < x + width; sx++) {
                    WorldSection data = world.acquireIfExists(this.mip, sx, sy, sz);
                    if (data == null) {
                        continue;
                    }
                    try {
                        data.copyDataTo(section);
                    } finally {
                        data.release();
                    }
                    if (!this.present) {
                        Arrays.fill(this.cells, 0, this.rows * this.width * this.depth, 0L);
                        this.present = true;
                    }
                    this.copy(section, (sx * span - x) / step, (sy * span - this.bottom) / step,
                            (sz * span - z) / step);
                }
            }
        }
        if (!this.present) {
            return false;
        }
        this.measureColumns(world.getMapper());
        return true;
    }

    /** Keep the canopy for drawing, but measure the depth of the surface and adjacent cliffs from solid ground. */
    private void measureColumns(Mapper mapper) {
        int plane = this.width * this.depth;
        Arrays.fill(this.tops, 0, plane, -1);
        Arrays.fill(this.ground, 0, plane, -1);
        Arrays.fill(this.settled, 0, plane, false);
        // Neighbours within a plane are contiguous. Vertical neighbours can be 32 KiB apart.
        int remaining = plane;
        for (int row = this.rows - 1; row >= 0 && remaining > 0; row--) {
            for (int i = 0; i < plane; i++) {
                if (this.settled[i]) {
                    continue;
                }
                long voxel = this.cells[row * plane + i];
                if (Mapper.isAir(voxel)) {
                    continue;
                }

                this.ground[i] = row * this.step;
                if (this.tops[i] < 0) {
                    this.tops[i] = this.ground[i];
                }
                BlockState state = mapper.getBlockStateFromBlockId(Mapper.getBlockId(voxel));
                if (state.isSolidRender() && !state.is(BlockTags.LOGS) && !state.is(BlockTags.LEAVES)) {
                    this.settled[i] = true;
                    remaining--;
                }
            }
        }
    }

    /** Intersect the Voxy section with the requested volume. Offsets are in voxels. */
    private void copy(long[] section, int x, int y, int z) {
        int start = Math.max(0, -x);
        int count = Math.min(SECTION, this.width - x) - start;
        for (int dy = Math.max(0, -y); dy < Math.min(SECTION, this.rows - y); dy++) {
            for (int dz = Math.max(0, -z); dz < Math.min(SECTION, this.depth - z); dz++) {
                int target = ((y + dy) * this.depth + z + dz) * this.width + x + start;
                System.arraycopy(section, WorldSection.getIndex(start, dy, dz), this.cells, target, count);
            }
        }
    }
}
