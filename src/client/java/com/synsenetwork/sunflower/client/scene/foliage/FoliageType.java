package com.synsenetwork.sunflower.client.scene.foliage;

/** How a block's quads take light and move in the wind, after the block classes of Complementary Unbound. */
enum FoliageType {
    /** Grass, flowers, crops: only what isn't on the ground moves. */
    GROUNDED(Shading.PLANT, Wave.PLANT),
    /** The upper halves of tall plants. */
    UPPER_HALF(Shading.PLANT, Wave.PLANT),
    /** Plants that are too stiff, wet or flat to move. */
    STILL(Shading.PLAIN_PLANT, Wave.NONE),
    FIREFLY_BUSH(Shading.PLAIN_PLANT, Wave.FIREFLY_BUSH),
    /** Only the plant's diagonal quads, not its pot. */
    POTTED(Shading.PLAIN_PLANT, Wave.NONE),
    /** Only the leaves, not the stalk. */
    BAMBOO(Shading.PLAIN_PLANT, Wave.NONE),
    LEAVES(Shading.LEAVES, Wave.LEAVES),
    STILL_LEAVES(Shading.LEAVES, Wave.NONE),
    /** Moves less than leaves do, to stay out of the blocks behind it. */
    VINE(Shading.VINE, Wave.LEAVES),
    /** The Nether's vines, which hold on to the blocks at their ends. */
    NETHER_VINE(Shading.NONE, Wave.PLANT);

    /** In vertices as the ordinal, mirrored by {@code Foliage} in {@code vertex_light_word.slang}. */
    enum Shading {
        NONE, PLANT, PLAIN_PLANT, LEAVES, VINE
    }

    /** In vertices as the ordinal, mirrored by {@code FoliageWave} in {@code vertex_light_word.slang}. */
    enum Wave {
        NONE, PLANT, LEAVES, FIREFLY_BUSH
    }

    final Shading shading;
    final Wave wave;

    FoliageType(Shading shading, Wave wave) {
        this.shading = shading;
        this.wave = wave;
    }
}
