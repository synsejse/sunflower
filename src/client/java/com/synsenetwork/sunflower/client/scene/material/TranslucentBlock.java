package com.synsenetwork.sunflower.client.scene.material;

import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a translucent quad is made of, as its ordinal in bits 8 to 11 of the light word. Mirrored by
 * {@code TranslucentBlock} in {@code vertex_light_word.slang}, which names them in the same order. Entities, particles
 * and all other blocks have none.
 */
public enum TranslucentBlock {
    NONE,
    WATER,
    /** A water surface seen from within the water. */
    WATER_INSIDE,
    GLASS,
    STAINED_GLASS,
    TINTED_GLASS,
    ICE,
    SLIME,
    HONEY;

    /** Above the ordinal: the upper or lower end of a pane that the next one covers. */
    static final int COVERED_BIT = 1 << 4;

    /**
     * What a block's own quads are made of, from the conventional tags that mods put their glass and ice in, and from
     * vanilla's blocks where a server sends no such tags. Fluids are left to the caller, which knows whether a quad
     * belongs to the fluid or to the block in it.
     */
    public static TranslucentBlock of(BlockState state) {
        if (state.is(ConventionalBlockTags.GLASS_BLOCKS_TINTED) || state.getBlock() instanceof TintedGlassBlock) {
            return TINTED_GLASS;
        }
        if (state.is(ConventionalBlockTags.GLASS_BLOCKS_COLORLESS)
                || state.is(ConventionalBlockTags.GLASS_PANES_COLORLESS)
                || state.is(Blocks.GLASS)
                || state.is(Blocks.GLASS_PANE)) {
            return GLASS;
        }
        if (state.is(ConventionalBlockTags.GLASS_BLOCKS) || state.is(ConventionalBlockTags.GLASS_PANES)) {
            return STAINED_GLASS;
        }
        if (state.is(ConventionalBlockTags.ICE) || state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE)) {
            return ICE;
        }

        return switch (state.getBlock()) {
            case StainedGlassBlock _, StainedGlassPaneBlock _ -> STAINED_GLASS;
            case SlimeBlock _ -> SLIME;
            case HoneyBlock _ -> HONEY;
            default -> NONE;
        };
    }

    /** Whether shaders join it with the same block around it, see {@code connectedUv} in {@code water_glass.slang}. */
    public boolean isGlass() {
        return this == GLASS || this == STAINED_GLASS || this == TINTED_GLASS;
    }
}
