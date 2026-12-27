package com.synsenetwork.sunflower.client.scene.material;

import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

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

    /**
     * What a block's own quads are made of, from the conventional tags that mods put their glass and ice in, and from
     * vanilla's blocks where a server sends no such tags. The caller knows whether a quad belongs to the block or to
     * the fluid in it.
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

    /**
     * What a fluid's quads are made of. Mods also tag fluids as water that merely can be swum in, such as blood. Those
     * bring a texture of their own.
     */
    public static TranslucentBlock of(FluidState fluid) {
        if (!fluid.is(FluidTags.WATER)) {
            return NONE;
        }

        FluidStateModelSet models = Minecraft.getInstance().getModelManager().getFluidStateModelSet();
        boolean looksLikeWater = models.get(fluid).stillMaterial().sprite()
                == models.get(Fluids.WATER.defaultFluidState()).stillMaterial().sprite();
        return looksLikeWater ? WATER : NONE;
    }

    /** Whether it is water that falls. The water in copper grates claims to do so as well, but it is a source. */
    public static boolean isFallingWater(FluidState fluid) {
        return fluid.getValueOrElse(FlowingFluid.FALLING, false) && !fluid.isSource() && of(fluid) == WATER;
    }

    /** Whether shaders join it with the same block around it, see {@code connectedUv} in {@code water_glass.slang}. */
    public boolean isGlass() {
        return this == GLASS || this == STAINED_GLASS || this == TINTED_GLASS;
    }
}
