package com.synsenetwork.sunflower.client.scene.distant;

import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * What a read has to know of each block state, by its number in Voxy, as it asks for the neighbours of every voxel.
 * Measured when a state first turns up. One reader only.
 */
final class VoxyBlocks {
    /**
     * @param isOpaque whether it hides everything behind it
     * @param isGround whether the surface of the terrain can't lie below it, unlike below a canopy or water
     */
    record Block(BlockState state, DistantShape shape, boolean isOpaque, boolean isGround) {
    }

    private final Mapper mapper;
    private Block[] blocks = new Block[0];
    /** What the shapes were measured from. Vanilla makes a new set on every resource reload. */
    private BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();

    VoxyBlocks(Mapper mapper) {
        this.mapper = mapper;
    }

    /** Before each read, so that a tile isn't measured from two sets of models. */
    void update() {
        BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
        if (models != this.models) {
            this.models = models;
            Arrays.fill(this.blocks, null);
        }
    }

    Block of(long voxel) {
        int id = Mapper.getBlockId(voxel);
        if (id >= this.blocks.length) {
            this.blocks = Arrays.copyOf(this.blocks, Math.max(this.mapper.getBlockStateCount(), id + 1));
        }
        Block block = this.blocks[id];
        if (block == null) {
            block = this.measure(this.mapper.getBlockStateFromBlockId(id));
            this.blocks[id] = block;
        }
        return block;
    }

    private Block measure(BlockState state) {
        DistantShape shape = DistantShape.of(state, this.models.get(state));
        // Seagrass, kelp and fences under water leave the water that they stand in.
        BlockState fluid = state.getFluidState().createLegacyBlock();
        if (shape.isEmpty() && !fluid.isAir() && fluid != state) {
            return this.measure(fluid);
        }
        return new Block(state, shape, shape.isFull() && ModelBlockRenderer.forceOpaque(false, state),
                state.isSolidRender() && !state.is(BlockTags.LOGS) && !state.is(BlockTags.LEAVES));
    }
}
