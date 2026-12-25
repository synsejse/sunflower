package com.synsenetwork.sunflower.client.scene.material;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

import java.util.Arrays;

/**
 * How much air the water of a section has taken in by falling. It gets more the deeper it falls, and brings it into the
 * water around the place where it lands. Shaders show it as white water, see {@code whiteWaterOn} in
 * {@code water_glass.slang}. Used by one mesh worker at a time.
 */
public final class FallingWater {
    /** Water has taken in all but 1/e of the air that it can hold after so many blocks. */
    private static final float BLOCKS_TO_WHITEN = 1.5F;
    /** From there on it stays the same. Low enough to end in the section above. */
    private static final int MAX_BLOCKS = 10;
    /** How far foam spreads around the place where water lands, in blocks. */
    public static final int REACH = 2;
    /** The columns that can bring foam to a block, and with them to its corners. */
    private static final int COLUMNS = 2 * REACH + 1;
    /** What water stirs up where it lands, on top of the air that it brings along. */
    private static final float CHURN = 0.275F;
    /** All that water can take in as it falls, in the units of {@code LightWord.air}. */
    private static final int FULL_AIR = 200;

    private static final int UNKNOWN = -1;
    private static final int WIDTH = SectionPos.SECTION_SIZE + 2 * REACH;
    /** With the level above the section, from which water falls onto its uppermost blocks. */
    private static final int HEIGHT = SectionPos.SECTION_SIZE + 1;

    private final RenderSectionRegion region;
    private final BlockPos origin;
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
    /** What {@link #blocksFallen} has found in and around the section, as neighbouring water shares most of it. */
    private final byte[] known = new byte[WIDTH * WIDTH * HEIGHT];
    /** How far water has fallen in the columns around the block when it lands there, row by row along x. */
    private final int[] landing = new int[COLUMNS * COLUMNS];
    /** How far it has at the lower end of the block, 0 if it doesn't fall there. */
    private int fallen;
    /** Whether that is the end of its fall. */
    private boolean lands;
    /** Whether it falls into the block from above. */
    private boolean fallsIn;
    private boolean isStill;

    FallingWater(RenderSectionRegion region, SectionPos section) {
        this.region = region;
        this.origin = section.origin();
        Arrays.fill(this.known, (byte) UNKNOWN);
    }

    /** Goes on with another block of the section, whose place in it this takes. */
    void moveTo(int blockX, int blockY, int blockZ) {
        this.fallen = this.blocksFallen(blockX, blockY, blockZ);
        this.fallsIn = this.fallen == 0 && this.isFalling(blockX, blockY + 1, blockZ);
        this.isStill = this.fallen == 0;
        if (this.fallen > 0) {
            this.lands = !this.isFalling(blockX, blockY - 1, blockZ);
            return;
        }

        for (int column = 0; column < this.landing.length; column++) {
            int x = blockX + column % COLUMNS - REACH;
            int z = blockZ + column / COLUMNS - REACH;
            int beside = this.blocksFallen(x, blockY, z);
            // What falls into a lake ends above its surface.
            this.landing[column] = beside > 0 ? beside : this.blocksFallen(x, blockY + 1, z);
            this.isStill &= this.landing[column] == 0;
        }
    }

    /** Whether the block is where water falls into other water, whose surface {@code FluidRendererMixin} adds. */
    boolean fallsIn() {
        return this.fallsIn;
    }

    /**
     * The air at a point of the block, as {@code LightWord.air} in {@code vertex_light_word.slang} reads it.
     *
     * @param x in blocks from the lower corner, like the other two
     */
    byte air(float x, float y, float z) {
        if (this.isStill) {
            return 0;
        }
        if (this.fallen > 0) {
            return this.packed(this.airAfter(this.fallen - y) + (this.lands ? CHURN * (1 - y) : 0));
        }

        float air = 0;
        for (int column = 0; column < this.landing.length; column++) {
            float besideX = Math.max(Math.abs(x + REACH - column % COLUMNS - 0.5F) - 0.5F, 0);
            float besideZ = Math.max(Math.abs(z + REACH - column / COLUMNS - 0.5F) - 0.5F, 0);
            float distance = (float) Math.hypot(besideX, besideZ);
            float landed = this.landing[column] > 0 ? this.airAfter(this.landing[column]) + CHURN / 2 : 0;
            air = Math.max(air, landed * (1 - distance / REACH));
        }
        return this.packed(air);
    }

    private byte packed(float air) {
        return (byte) Math.round(FULL_AIR * air);
    }

    /** As a share of what water can take in. */
    private float airAfter(float blocks) {
        return blocks <= 0 ? 0 : 1 - (float) Math.exp(-blocks / BLOCKS_TO_WHITEN);
    }

    /** Through how many blocks water has come at the lower end of one that it falls in, 0 for any other. */
    private int blocksFallen(int x, int y, int z) {
        int index = (y * WIDTH + z + REACH) * WIDTH + x + REACH;
        if (this.known[index] == UNKNOWN) {
            byte blocks = 0;
            while (blocks < MAX_BLOCKS && this.isFalling(x, y + blocks, z)) {
                blocks++;
            }
            this.known[index] = blocks;
        }
        return this.known[index];
    }

    private boolean isFalling(int x, int y, int z) {
        return isFalling(this.region.getFluidState(this.position.setWithOffset(this.origin, x, y, z)));
    }

    /** The water in copper grates claims to fall as well, but it is a source. */
    public static boolean isFalling(FluidState fluid) {
        return fluid.getValueOrElse(FlowingFluid.FALLING, false) && !fluid.isSource()
                && TranslucentBlock.of(fluid) == TranslucentBlock.WATER;
    }
}
