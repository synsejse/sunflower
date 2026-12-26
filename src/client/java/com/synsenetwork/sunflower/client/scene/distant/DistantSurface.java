package com.synsenetwork.sunflower.client.scene.distant;

import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * The faces of one tile at one voxel width. Any thread after the read. Parallel arrays keep millions of faces
 * out of the object graph. Heights are absolute and stay at full precision for slabs and water.
 */
final class DistantSurface {
    private static final Direction[] DIRECTIONS = Direction.values();
    // Two offsets within DistantTile.SIZE, the power of two that is the voxel width in blocks, the side, eight glass
    // connections, the inset, and whether something grows on it.
    private static final int OFFSET_BITS = Integer.numberOfTrailingZeros(DistantTile.SIZE);
    private static final int OFFSET_MASK = DistantTile.SIZE - 1;
    private static final int SIZE_SHIFT = 2 * OFFSET_BITS;
    private static final int SIZE_MASK = 7;
    private static final int DIRECTION_SHIFT = SIZE_SHIFT + 3;
    private static final int DIRECTION_MASK = 7;
    private static final int CONNECTIONS_SHIFT = DIRECTION_SHIFT + 3;
    private static final int CONNECTIONS_MASK = 0xFF;
    private static final int INSET_SHIFT = CONNECTIONS_SHIFT + 8;
    private static final int COVERED_BIT = 1 << INSET_SHIFT + DistantShape.INSET_BITS;
    private static final int LIGHT_SHIFT = 24;
    private static final int TINT_MASK = 0xFFFFFF;

    /** Voxel widths are powers of two. Unexplored tiles of the same width need only one empty surface. */
    private static final DistantSurface[] EMPTY = IntStream.rangeClosed(0, OFFSET_BITS)
            .mapToObj(shift -> new DistantSurface(1 << shift, new Builder())).toArray(DistantSurface[]::new);

    private final int step;
    private final int[] layout;
    private final int[] colors;
    private final float[] bottoms;
    private final float[] tops;
    private final BlockState[] states;

    private DistantSurface(int step, Builder source) {
        this.step = step;
        this.layout = Arrays.copyOf(source.layout, source.count);
        this.colors = Arrays.copyOf(source.colors, source.count);
        this.bottoms = Arrays.copyOf(source.bottoms, source.count);
        this.tops = Arrays.copyOf(source.tops, source.count);
        this.states = Arrays.copyOf(source.states, source.count);
    }

    static DistantSurface empty(int step) {
        return EMPTY[Integer.numberOfTrailingZeros(step)];
    }

    /** Scratch of a single Voxy reader. Only changed surfaces leave the worker with their own arrays. */
    static final class Builder {
        private int[] layout = new int[0];
        private int[] colors = new int[0];
        private float[] bottoms = new float[0];
        private float[] tops = new float[0];
        private BlockState[] states = new BlockState[0];
        private int count;

        void clear() {
            Arrays.fill(this.states, 0, this.count, null);
            this.count = 0;
        }

        void add(int x, float bottom, int z, int size, Direction direction, BlockState state, int tint,
                 boolean isCovered, int light, float top, int connections, int inset) {
            if (this.count == this.layout.length) {
                int capacity = Math.max(DistantTile.SIZE, this.count * 2);
                this.layout = Arrays.copyOf(this.layout, capacity);
                this.colors = Arrays.copyOf(this.colors, capacity);
                this.bottoms = Arrays.copyOf(this.bottoms, capacity);
                this.tops = Arrays.copyOf(this.tops, capacity);
                this.states = Arrays.copyOf(this.states, capacity);
            }

            this.layout[this.count] = x | z << OFFSET_BITS | Integer.numberOfTrailingZeros(size) << SIZE_SHIFT
                    | direction.ordinal() << DIRECTION_SHIFT | connections << CONNECTIONS_SHIFT
                    | inset << INSET_SHIFT | (isCovered ? COVERED_BIT : 0);
            this.colors[this.count] = (tint & TINT_MASK) | light << LIGHT_SHIFT;
            this.bottoms[this.count] = bottom;
            this.tops[this.count] = top;
            this.states[this.count++] = state;
        }

        DistantSurface finish(int step, @Nullable DistantSurface previous) {
            if (previous != null && previous.step == step && previous.count() == this.count
                    && Arrays.equals(this.layout, 0, this.count, previous.layout, 0, this.count)
                    && Arrays.equals(this.colors, 0, this.count, previous.colors, 0, this.count)
                    && Arrays.equals(this.bottoms, 0, this.count, previous.bottoms, 0, this.count)
                    && Arrays.equals(this.tops, 0, this.count, previous.tops, 0, this.count)
                    && Arrays.equals(this.states, 0, this.count, previous.states, 0, this.count)) {
                return previous;
            }
            return this.count == 0 ? empty(step) : new DistantSurface(step, this);
        }
    }

    /** A split tile keeps the BLASes of sections whose faces have not changed, even if their indices have. */
    boolean matches(IntList faces, DistantSurface other, @Nullable IntList before) {
        if (before == null || faces.size() != before.size()) {
            return false;
        }
        for (int i = 0; i < faces.size(); i++) {
            int a = faces.getInt(i);
            int b = before.getInt(i);
            if (this.layout[a] != other.layout[b] || this.colors[a] != other.colors[b]
                    || this.states[a] != other.states[b] || Float.compare(this.bottoms[a], other.bottoms[b]) != 0
                    || Float.compare(this.tops[a], other.tops[b]) != 0) {
                return false;
            }
        }
        return true;
    }

    int step() {
        return this.step;
    }

    boolean isEmpty() {
        return this.layout.length == 0;
    }

    int count() {
        return this.layout.length;
    }

    int x(int i) {
        return this.layout[i] & OFFSET_MASK;
    }

    int z(int i) {
        return this.layout[i] >>> OFFSET_BITS & OFFSET_MASK;
    }

    int size(int i) {
        return 1 << (this.layout[i] >>> SIZE_SHIFT & SIZE_MASK);
    }

    Direction direction(int i) {
        return DIRECTIONS[this.layout[i] >>> DIRECTION_SHIFT & DIRECTION_MASK];
    }

    int connections(int i) {
        return this.layout[i] >>> CONNECTIONS_SHIFT & CONNECTIONS_MASK;
    }

    /** See {@link DistantShape#inset}. */
    int inset(int i) {
        return this.layout[i] >>> INSET_SHIFT & DistantShape.INSET_STEPS - 1;
    }

    /** Whether a {@link DistantCover} lies on it. The tint is the whole color then. */
    boolean isCovered(int i) {
        return (this.layout[i] & COVERED_BIT) != 0;
    }

    /** The plane that a side lies in, in blocks from the tile along the axis that it faces. */
    float plane(int i) {
        float inset = (float) this.inset(i) * this.step / DistantShape.INSET_STEPS;
        return switch (this.direction(i)) {
            case WEST -> this.x(i) + inset;
            case EAST -> this.x(i) + this.size(i) - inset;
            case NORTH -> this.z(i) + inset;
            case SOUTH -> this.z(i) + this.size(i) - inset;
            case DOWN -> this.bottom(i);
            case UP -> this.top(i);
        };
    }

    int tint(int i) {
        return this.colors[i] & TINT_MASK;
    }

    int light(int i) {
        return this.colors[i] >>> LIGHT_SHIFT;
    }

    float bottom(int i) {
        return this.bottoms[i];
    }

    float top(int i) {
        return this.tops[i];
    }

    BlockState state(int i) {
        return this.states[i];
    }
}
