package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.material.TranslucentBlock;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * How distant terrain draws a block state: as a box as high as the block's model reaches, with the sides that the model
 * mostly covers when looked at from that side. Taken from the model and the collision shape that every block has, so
 * that modded blocks need no list: stairs are cubes, slabs half of one, glass, a row of panes or a wall is a wall, and
 * what covers too little (fences, chains) stays out. So do most things without collision, such as grass, torches and
 * cobwebs. Crops, vines and petals are in, whose pictures cover a whole side and hide the color of what they grow on.
 *
 * @param bottom lower edge in voxels from the voxel's floor, 0 to 1
 * @param top    upper edge in the same, above {@code bottom}
 * @param sides  one bit per {@link Direction#ordinal()} of the sides that are drawn
 * @param insets {@link #INSET_BITS} for each of them: how deep inside the voxel it stands, see {@link #inset}
 */
record DistantShape(float bottom, float top, int sides, int insets, boolean isGlass, boolean isWater) {
    /** Steps in which a side can stand inside its voxel: vines are close to the block behind, panes in the middle. */
    static final int INSET_BITS = 3;
    static final int INSET_STEPS = 1 << INSET_BITS;

    private static final Direction[] DIRECTIONS = Direction.values();
    private static final int ALL_SIDES = (1 << DIRECTIONS.length) - 1;

    static final DistantShape NONE = new DistantShape(0, 0, 0, 0, false, false);
    /** Fluids, whose surface the mesher takes from the fluid around them. */
    private static final DistantShape FLUID = new DistantShape(0, 1, ALL_SIDES, 0, false, false);
    private static final DistantShape WATER = new DistantShape(0, 1, ALL_SIDES, 0, false, true);

    /** Under which a model has its quads: a neighbour that hides them, or none. */
    private static final Direction[] CULLINGS = Arrays.copyOf(DIRECTIONS, DIRECTIONS.length + 1);
    /** Share of a side that the model has to cover to be drawn: a stair's side has 3/4, a fence's about half. */
    private static final float MIN_COVERAGE = 0.75F;
    /** Points per edge at which a side's coverage is sampled, fine enough for the 1/16 steps of models. */
    private static final int SAMPLES = 8;

    /** Any thread: vanilla's section workers read the same models. */
    static DistantShape of(BlockState state, BlockStateModel model) {
        if (isFluid(state)) {
            return TranslucentBlock.of(state.getFluidState()) == TranslucentBlock.WATER ? WATER : FLUID;
        }
        if (state.getRenderShape() != RenderShape.MODEL) {
            return NONE;
        }
        // Plants, torches and the like. Things sink into thin and powder snow too, but it is a box.
        boolean isThin = !state.is(BlockTags.SNOW)
                && state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
        if (isThin && !state.getFluidState().isEmpty()) {
            return NONE;
        }

        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(0), parts);
        List<QuadBounds> quads = new ArrayList<>();
        float[] depths = new float[DIRECTIONS.length];
        Arrays.fill(depths, 1);
        for (BlockStateModelPart part : parts) {
            for (Direction culling : CULLINGS) {
                for (BakedQuad quad : part.getQuads(culling)) {
                    QuadBounds bounds = QuadBounds.of(quad);
                    if (isThin && !bounds.isFlat()) {
                        // The crossed quads of grass and flowers would cost more than they show from afar.
                        if (bounds.isLarge()) {
                            return NONE;
                        }
                        // The stems below petals.
                        continue;
                    }
                    quads.add(bounds);
                    int side = quad.direction().ordinal();
                    depths[side] = Math.min(depths[side], bounds.depth(quad.direction()));
                }
            }
        }
        float bottom = 1;
        float top = 0;
        for (QuadBounds quad : quads) {
            bottom = Math.min(bottom, quad.minY());
            top = Math.max(top, quad.maxY());
        }
        bottom = Math.clamp(bottom, 0, 1);
        top = Math.clamp(top, 0, 1);
        if (top <= bottom) {
            return NONE;
        }

        int sides = 0;
        int insets = 0;
        for (Direction direction : DIRECTIONS) {
            float depth = depths[direction.ordinal()];
            boolean isUpright = direction.getAxis() != Direction.Axis.Y;
            // The quads of a vine at the ceiling lie close to it, but the lower end of its box is at the floor.
            boolean isInside = isThin && !isUpright && depth > (direction == Direction.UP ? 1 - top : 0);
            // The low sides of a pressure plate and the board of a sign don't stand for a whole side as a crop does.
            float coverage = isThin ? coverage(quads, direction.getAxis(), 0, 1)
                    : coverage(quads, direction.getAxis(), bottom, top);
            if (isInside || coverage < MIN_COVERAGE) {
                continue;
            }

            sides |= 1 << direction.ordinal();
            if (isUpright) {
                int inset = Math.clamp((int) (depth * INSET_STEPS), 0, INSET_STEPS - 1);
                insets |= inset << direction.ordinal() * INSET_BITS;
            }
        }
        return sides == 0 ? NONE
                : new DistantShape(bottom, top, sides, insets, TranslucentBlock.of(state).isGlass(), false);
    }

    /** Whether the block is drawn as its fluid: water, lava, bubble columns, and the fluids of mods. */
    static boolean isFluid(BlockState state) {
        return state.getRenderShape() != RenderShape.MODEL && !state.getFluidState().isEmpty();
    }

    /**
     * Share of the drawn side that the quads cover when looked at along {@code axis}. Quads that lie along the axis
     * cover nothing.
     */
    private static float coverage(List<QuadBounds> quads, Direction.Axis axis, float bottom, float top) {
        int covered = 0;
        for (int row = 0; row < SAMPLES; row++) {
            for (int column = 0; column < SAMPLES; column++) {
                // Sides span the box's height, the top and bottom its whole floor.
                float u = (column + 0.5F) / SAMPLES;
                float v = (row + 0.5F) / SAMPLES;
                float x = u;
                float y = axis == Direction.Axis.Y ? 0 : bottom + v * (top - bottom);
                float z = axis == Direction.Axis.X ? u : v;
                for (QuadBounds quad : quads) {
                    if (quad.covers(axis, x, y, z)) {
                        covered++;
                        break;
                    }
                }
            }
        }
        return (float) covered / (SAMPLES * SAMPLES);
    }

    boolean isEmpty() {
        return this.sides == 0;
    }

    boolean has(Direction direction) {
        return (this.sides & 1 << direction.ordinal()) != 0;
    }

    /**
     * How deep a side stands in the voxel, in voxels / {@link #INSET_STEPS}. 0 for the top and the bottom, whose
     * height says it.
     */
    int inset(Direction direction) {
        return this.insets >>> direction.ordinal() * INSET_BITS & INSET_STEPS - 1;
    }

    /** Whether it fills the voxel, so that the same block beside it hides the side between them. */
    boolean isFull() {
        return this.bottom == 0 && this.top == 1 && this.sides == ALL_SIDES;
    }
}
