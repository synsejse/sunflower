package com.synsenetwork.sunflower.client.render.environment;

import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;

/** Which blocks of one layer of the world around the camera are water, for {@link Wakes}. Render thread only. */
final class WaterMap {
    /** Along x, one bit each, and along z, one row each. */
    static final int BLOCKS = Long.SIZE;
    /** Looked at again each time, in turns, as blocks change. */
    private static final int REFRESHED_ROWS = 2;

    private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
    private long[] rows = new long[BLOCKS];
    private int nextRow;

    /** Looks at all blocks from {@code corner} on. */
    void fill(ClientLevel level, BlockPos corner) {
        for (int z = 0; z < BLOCKS; z++) {
            this.rows[z] = this.look(level, corner, z, 0, 0);
        }
    }

    /** Moves on from {@code lastCorner} to {@code corner}, and only looks at the blocks that are new. */
    void move(ClientLevel level, BlockPos lastCorner, BlockPos corner) {
        int stepX = corner.getX() - lastCorner.getX();
        int stepZ = corner.getZ() - lastCorner.getZ();
        if (Math.abs(stepX) >= BLOCKS || Math.abs(stepZ) >= BLOCKS) {
            this.fill(level, corner);
            return;
        }

        if (stepX != 0 || stepZ != 0) {
            long[] moved = new long[BLOCKS];
            long known = stepX >= 0 ? -1L >>> stepX : -1L << -stepX;
            for (int z = 0; z < BLOCKS; z++) {
                int last = z + stepZ;
                boolean isNew = last < 0 || last >= BLOCKS;
                long row = isNew ? 0 : stepX >= 0 ? this.rows[last] >>> stepX : this.rows[last] << -stepX;
                moved[z] = this.look(level, corner, z, isNew ? 0 : known, row);
            }
            this.rows = moved;
        }

        for (int i = 0; i < REFRESHED_ROWS; i++) {
            this.rows[this.nextRow] = this.look(level, corner, this.nextRow, 0, 0);
            this.nextRow = (this.nextRow + 1) % BLOCKS;
        }
    }

    /** A row whose {@code known} blocks are those of {@code row}. */
    private long look(ClientLevel level, BlockPos corner, int z, long known, long row) {
        for (int x = 0; x < BLOCKS; x++) {
            long bit = 1L << x;
            if ((known & bit) != 0) {
                continue;
            }

            this.block.set(corner.getX() + x, corner.getY(), corner.getZ() + z);
            if (level.getFluidState(this.block).is(FluidTags.WATER)) {
                row |= bit;
            }
        }
        return row;
    }

    /** {@code WakeFrame.water} in {@code wake_field.slang}. */
    void write(Std140Writer out) {
        for (long row : this.rows) {
            out.put((int) row).put((int) (row >>> Integer.SIZE));
        }
    }
}
