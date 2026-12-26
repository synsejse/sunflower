package com.synsenetwork.sunflower.client.scene.distant;

import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What a read has to know of each block state, by its number in Voxy, as it asks for the neighbours of every voxel.
 * Measured when a state first turns up. One reader only.
 */
final class VoxyBlocks {
    /**
     * @param isOpaque whether it hides everything behind it
     * @param isGround whether the surface of the terrain can't lie below it, unlike below a canopy or water
     * @param top      what the {@link #cover} of the block above it lies on, null where none is drawn
     * @param cover    what it does to the ground below, if it isn't drawn itself
     */
    record Block(BlockState state, DistantShape shape, boolean isOpaque, boolean isGround, @Nullable Top top,
                 @Nullable DistantCover cover) {
    }

    /** @param color average of the texture as 0xRRGGBB, before the biome tints it */
    record Top(int color, boolean isTinted) {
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
        BlockStateModel model = this.models.get(state);
        DistantShape shape = DistantShape.of(state, model);
        // Seagrass, kelp and fences under water leave the water that they stand in.
        BlockState fluid = state.getFluidState().createLegacyBlock();
        if (shape.isEmpty() && !fluid.isAir() && fluid != state) {
            return this.measure(fluid);
        }

        boolean isOpaque = shape.isFull() && ModelBlockRenderer.forceOpaque(false, state);
        boolean isGround = state.isSolidRender() && !state.is(BlockTags.LOGS) && !state.is(BlockTags.LEAVES);
        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(0), parts);
        // Snow lies on top of snowy grass, see DistantMaterials.
        DistantSide side = isGround && !state.getValueOrElse(BlockStateProperties.SNOWY, false)
                ? DistantSide.of(parts, Direction.UP) : null;
        Top top = side == null ? null
                : new Top(DistantSide.summary(side.quad()).color(), side.quad().materialInfo().isTinted());
        return new Block(state, shape, isOpaque, isGround, top, shape.isEmpty() ? DistantCover.of(parts) : null);
    }
}
