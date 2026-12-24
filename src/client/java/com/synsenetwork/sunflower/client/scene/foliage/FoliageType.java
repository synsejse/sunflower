package com.synsenetwork.sunflower.client.scene.foliage;

/**
 * How a block's quads take light and move in the wind, after the block classes of Complementary Unbound, and whether
 * they give way to whoever walks through them.
 */
enum FoliageType {
    /** Grass, flowers, crops: only what isn't on the ground moves. */
    GROUNDED(Shading.PLANT, Wave.PLANT, true),
    /** The upper halves of tall plants. */
    UPPER_HALF(Shading.PLANT, Wave.PLANT, true),
    /** Plants that are too stiff, wet or flat to move. */
    STILL(Shading.PLANT, Wave.NONE, false),
    FIREFLY_BUSH(Shading.PLANT, Wave.FIREFLY_BUSH, true),
    /** Only the plant's diagonal quads, not its pot. */
    POTTED(Shading.PLANT, Wave.NONE, false),
    /** Only the leaves, not the stalk. */
    BAMBOO(Shading.PLANT, Wave.NONE, false),
    LEAVES(Shading.LEAVES, Wave.LEAVES, false),
    STILL_LEAVES(Shading.LEAVES, Wave.NONE, false),
    /** Moves less than leaves do, to stay out of the blocks behind it. */
    VINE(Shading.LEAVES, Wave.LEAVES, false),
    /** The Nether's vines, which hold on to the blocks at their ends. */
    NETHER_VINE(Shading.NONE, Wave.PLANT, false),
    /** Plants of mods that stand on the ground. As nobody knows their shapes, whatever is next to a block holds on. */
    WILD(Shading.PLANT, Wave.PLANT, true),
    /** Those that hang down or grow on walls. */
    WILD_HANGING(Shading.LEAVES, Wave.PLANT, false);

    /** In vertices as the ordinal, mirrored by {@code Foliage} in {@code vertex_light_word.slang}. */
    enum Shading {
        NONE, PLANT, LEAVES
    }

    /** In vertices as the ordinal, mirrored by {@code FoliageWave} in {@code vertex_light_word.slang}. */
    enum Wave {
        NONE, PLANT, LEAVES, FIREFLY_BUSH
    }

    final Shading shading;
    final Wave wave;
    final boolean bends;

    FoliageType(Shading shading, Wave wave, boolean bends) {
        this.shading = shading;
        this.wave = wave;
        this.bends = bends;
    }
}
