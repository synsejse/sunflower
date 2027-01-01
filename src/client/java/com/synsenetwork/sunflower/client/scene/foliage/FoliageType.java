package com.synsenetwork.sunflower.client.scene.foliage;

import com.synsenetwork.sunflower.client.data.Foliage;
import com.synsenetwork.sunflower.client.data.FoliageWave;

/**
 * How a block's quads take light and move in the wind, after the block classes of Complementary Unbound, and whether
 * they give way to whoever walks through them.
 */
enum FoliageType {
    /** Grass, flowers, crops: only what isn't on the ground moves. */
    GROUNDED(Foliage.PLANT, FoliageWave.PLANT, true),
    /** The upper halves of tall plants. */
    UPPER_HALF(Foliage.PLANT, FoliageWave.PLANT, true),
    /** Plants that are too stiff, wet or flat to move. */
    STILL(Foliage.PLANT, FoliageWave.NONE, false),
    FIREFLY_BUSH(Foliage.PLANT, FoliageWave.FIREFLY_BUSH, true),
    /** Only the plant's diagonal quads, not its pot. */
    POTTED(Foliage.PLANT, FoliageWave.NONE, false),
    /** Only the leaves, not the stalk. */
    BAMBOO(Foliage.PLANT, FoliageWave.NONE, false),
    LEAVES(Foliage.LEAVES, FoliageWave.LEAVES, false),
    STILL_LEAVES(Foliage.LEAVES, FoliageWave.NONE, false),
    /** Moves less than leaves do, to stay out of the blocks behind it. */
    VINE(Foliage.LEAVES, FoliageWave.LEAVES, false),
    /** The Nether's vines, which hold on to the blocks at their ends. */
    NETHER_VINE(Foliage.NONE, FoliageWave.PLANT, false),
    /** Plants of mods that stand on the ground. As nobody knows their shapes, whatever is next to a block holds on. */
    WILD(Foliage.PLANT, FoliageWave.PLANT, true),
    /** Those that hang down or grow on walls. */
    WILD_HANGING(Foliage.LEAVES, FoliageWave.PLANT, false);

    final Foliage shading;
    final FoliageWave wave;
    final boolean bends;

    FoliageType(Foliage shading, FoliageWave wave, boolean bends) {
        this.shading = shading;
        this.wave = wave;
        this.bends = bends;
    }
}
