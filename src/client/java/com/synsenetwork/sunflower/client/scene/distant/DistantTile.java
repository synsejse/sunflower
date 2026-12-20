package com.synsenetwork.sunflower.client.scene.distant;

import it.unimi.dsi.fastutil.HashCommon;

/** Block origin of a 4×4 chunk tile, which is read from Voxy and built into meshes as a whole. */
public record DistantTile(int x, int z) {
    /** Width in blocks. */
    static final int SIZE = 64;

    /**
     * Voxel widths in blocks of a tile and its four neighbours. A border samples the neighbour at its own width, even
     * where the detail changes, so that the faces on both sides of it agree.
     */
    record Sampling(int step, int west, int east, int north, int south) {
    }

    static DistantTile containing(int x, int z) {
        return new DistantTile(Math.floorDiv(x, SIZE) * SIZE, Math.floorDiv(z, SIZE) * SIZE);
    }

    /**
     * The record's own hash, 31 x + z, is the same for up to five tiles within reach, and a HashMap of the 13,000 tiles
     * at the largest radius puts up to nine of them in one bucket. Tile numbers in one long and mixed spread them as
     * random numbers would.
     */
    @Override
    public int hashCode() {
        long tileNumbers = (long) (this.x / SIZE) << Integer.SIZE | (this.z / SIZE) & 0xFFFFFFFFL;
        return HashCommon.long2int(HashCommon.mix(tileNumbers));
    }
}
