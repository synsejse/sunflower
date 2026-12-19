package com.synsenetwork.sunflower.client.render.post;

/**
 * How many levels the bloom of an image has, for the picture and for what the hands hold alike. See
 * {@code BloomTile.levelOf} in {@code bloom_tiles.slang}.
 */
public record BloomPyramid(int width, int height) {
    static final int MAX_REFERENCE_WIDTH = 1920;
    static final int MAX_REFERENCE_HEIGHT = 1080;
    private static final int LAST_TILE_LOD = 7;

    public int levels() {
        int halfWidth = Math.max(this.width / 2, 1);
        int halfHeight = Math.max(this.height / 2, 1);
        double enlargement = Math.max(1,
                Math.max((double) this.width / MAX_REFERENCE_WIDTH, (double) this.height / MAX_REFERENCE_HEIGHT));
        // The first level has already halved the screen once, so the last one's index is one less than its LOD.
        int neededLevels = LAST_TILE_LOD + (int) Math.ceil(Math.log(enlargement) / Math.log(2));
        int possibleLevels = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(halfWidth, halfHeight));
        return Math.min(neededLevels, possibleLevels);
    }
}
