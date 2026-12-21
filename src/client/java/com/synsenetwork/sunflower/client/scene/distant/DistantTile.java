package com.synsenetwork.sunflower.client.scene.distant;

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

    /** Tile numbers fit in two signed words, including at the negative world border. */
    static long key(int x, int z) {
        return (long) Math.floorDiv(x, SIZE) << Integer.SIZE | Integer.toUnsignedLong(Math.floorDiv(z, SIZE));
    }
}
