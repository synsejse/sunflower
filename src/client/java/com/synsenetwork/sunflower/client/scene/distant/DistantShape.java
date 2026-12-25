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
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.List;

/**
 * How distant terrain draws a block state: as a box across the whole voxel, as high as the block's model reaches, with
 * the sides that the model mostly covers when looked at from that side. Taken from the model and the collision shape
 * that every block has, so that modded blocks need no list: stairs are cubes, slabs half of one, glass, a row of panes
 * or a wall is a wall, and what has no collision (plants, torches, cobwebs) or covers too little (fences, chains) stays
 * out.
 *
 * @param bottom lower edge in voxels from the voxel's floor, 0 to 1
 * @param top    upper edge in the same, above {@code bottom}
 * @param sides  one bit per {@link Direction#ordinal()} of the sides that are drawn
 */
record DistantShape(float bottom, float top, int sides, boolean isGlass, boolean isWater) {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final int ALL_SIDES = (1 << DIRECTIONS.length) - 1;

    static final DistantShape NONE = new DistantShape(0, 0, 0, false, false);
    /** Fluids, whose surface the mesher takes from the fluid around them. */
    private static final DistantShape FLUID = new DistantShape(0, 1, ALL_SIDES, false, false);
    private static final DistantShape WATER = new DistantShape(0, 1, ALL_SIDES, false, true);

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
        // Plants, torches and the like. Things sink into thin and powder snow too, but it hides the ground.
        if (!state.is(BlockTags.SNOW)
                && state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()) {
            return NONE;
        }

        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(0), parts);
        List<BakedQuad> quads = new ArrayList<>();
        float bottom = 1;
        float top = 0;
        for (BlockStateModelPart part : parts) {
            for (Direction direction : DIRECTIONS) {
                quads.addAll(part.getQuads(direction));
            }
            quads.addAll(part.getQuads(null));
        }
        for (BakedQuad quad : quads) {
            for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
                bottom = Math.min(bottom, quad.position(vertex).y());
                top = Math.max(top, quad.position(vertex).y());
            }
        }
        bottom = Math.clamp(bottom, 0, 1);
        top = Math.clamp(top, 0, 1);
        if (top <= bottom) {
            return NONE;
        }

        int sides = 0;
        for (Direction direction : DIRECTIONS) {
            if (coverage(quads, direction.getAxis(), bottom, top) >= MIN_COVERAGE) {
                sides |= 1 << direction.ordinal();
            }
        }
        return sides == 0 ? NONE
                : new DistantShape(bottom, top, sides, TranslucentBlock.of(state).isGlass(), false);
    }

    /** Whether the block is drawn as its fluid: water, lava, bubble columns, and the fluids of mods. */
    static boolean isFluid(BlockState state) {
        return state.getRenderShape() != RenderShape.MODEL && !state.getFluidState().isEmpty();
    }

    /**
     * Share of the drawn side that the quads cover when looked at along {@code axis}. Quads that lie along the axis
     * cover nothing.
     */
    private static float coverage(List<BakedQuad> quads, Direction.Axis axis, float bottom, float top) {
        int covered = 0;
        for (int row = 0; row < SAMPLES; row++) {
            for (int column = 0; column < SAMPLES; column++) {
                // Sides span the box's height, the top and bottom its whole floor.
                float u = (column + 0.5F) / SAMPLES;
                float v = (row + 0.5F) / SAMPLES;
                float x = u;
                float y = axis == Direction.Axis.Y ? 0 : bottom + v * (top - bottom);
                float z = axis == Direction.Axis.X ? u : v;
                for (BakedQuad quad : quads) {
                    if (contains(quad, axis, x, y, z)) {
                        covered++;
                        break;
                    }
                }
            }
        }
        return (float) covered / (SAMPLES * SAMPLES);
    }

    /** Whether the point lies inside the quad's bounds on the two coordinates other than {@code axis}. */
    private static boolean contains(BakedQuad quad, Direction.Axis axis, float x, float y, float z) {
        float minX = 1, minY = 1, minZ = 1, maxX = 0, maxY = 0, maxZ = 0;
        for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
            Vector3fc position = quad.position(vertex);
            minX = Math.min(minX, position.x());
            minY = Math.min(minY, position.y());
            minZ = Math.min(minZ, position.z());
            maxX = Math.max(maxX, position.x());
            maxY = Math.max(maxY, position.y());
            maxZ = Math.max(maxZ, position.z());
        }
        return (axis == Direction.Axis.X || x > minX && x < maxX)
                && (axis == Direction.Axis.Y || y > minY && y < maxY)
                && (axis == Direction.Axis.Z || z > minZ && z < maxZ);
    }

    boolean isEmpty() {
        return this.sides == 0;
    }

    boolean has(Direction direction) {
        return (this.sides & 1 << direction.ordinal()) != 0;
    }

    /** Whether it fills the voxel, so that the same block beside it hides the side between them. */
    boolean isFull() {
        return this.bottom == 0 && this.top == 1 && this.sides == ALL_SIDES;
    }
}
