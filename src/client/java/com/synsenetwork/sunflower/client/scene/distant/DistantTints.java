package com.synsenetwork.sunflower.client.scene.distant;

import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The biome colour of a distant block, from the block's own tint sources as vanilla registers them, the way Voxy's
 * renderer finds it: they see a world of air whose every position lies in the voxel's biome. Spruce leaves keep their
 * fixed colour, grass and water take the biome's, and modded blocks whatever their mod gives them. Worker only.
 */
final class DistantTints implements BlockAndTintGetter {
    /** Where nothing tints: white, which leaves the texture as it is. */
    private static final int UNTINTED = 0xFFFFFF;
    private static final int RGB_MASK = 0xFFFFFF;
    /** What tint sources return when they have no colour for a block. */
    private static final int NO_COLOR = -1;

    private final BlockColors colors = Minecraft.getInstance().getBlockColors();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private @Nullable Biome biome;

    /** As 0xRRGGBB, at world position {@code x}, {@code z}, from the first of the block's sources that has one. */
    int color(BlockState state, Biome biome, int x, int z) {
        this.biome = biome;
        this.pos.set(x, 0, z);
        if (DistantShape.isFluid(state)) {
            FluidModel fluid =
                    Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(state.getFluidState());
            BlockTintSource source = fluid.tintSource();
            int color = source == null ? NO_COLOR : source.colorInWorld(state, this, this.pos);
            return color == NO_COLOR ? UNTINTED : color & RGB_MASK;
        }

        List<BlockTintSource> sources = this.colors.getTintSources(state);
        for (int i = 0; i < sources.size(); i++) {
            int color = sources.get(i).colorInWorld(state, this, this.pos);
            if (color != NO_COLOR) {
                return color & RGB_MASK;
            }
        }
        return UNTINTED;
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver color) {
        return color.getColor(this.biome, pos.getX(), pos.getZ());
    }

    @Override
    public CardinalLighting cardinalLighting() {
        return CardinalLighting.DEFAULT;
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return LevelLightEngine.EMPTY;
    }

    @Override
    public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return Blocks.AIR.defaultBlockState();
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return Fluids.EMPTY.defaultFluidState();
    }

    @Override
    public int getHeight() {
        return 0;
    }

    @Override
    public int getMinY() {
        return 0;
    }
}
