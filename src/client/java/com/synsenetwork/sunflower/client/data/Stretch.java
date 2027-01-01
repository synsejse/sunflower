package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;

/**
 * {@code Stretch} in {@code bending.slang}: a straight part of someone's way through plants. Ages are 0 where someone
 * is now and 1 where plants have straightened up again.
 *
 * @param from   between the feet, like {@code to}
 * @param radius of whoever went there
 */
public record Stretch(Vec3 from, Vec3 to, float fromAge, float toAge, float radius, float height)
        implements ShaderStruct {
    public static final int SIZE_BYTES = 48;
    /** {@code REACH} in {@code bending.slang}, and a block for what grows out of its own. */
    private static final double REACH_BLOCKS = 1.6;

    /** Whether plants in the section with this corner may lean away from it. */
    public boolean reaches(BlockPos section) {
        double reach = this.radius + REACH_BLOCKS;
        return this.overlaps(this.from.x, this.to.x, reach, section.getX())
                && this.overlaps(this.from.y, this.to.y, reach + this.height, section.getY())
                && this.overlaps(this.from.z, this.to.z, reach, section.getZ());
    }

    private boolean overlaps(double from, double to, double reach, int corner) {
        return Math.max(from, to) + reach > corner && Math.min(from, to) - reach < corner + SectionPos.SECTION_SIZE;
    }

    /** As the shader needs it, with positions that count from the corner of a section. */
    public Stretch in(BlockPos section) {
        Vec3 corner = Vec3.atLowerCornerOf(section);
        return new Stretch(this.from.subtract(corner), this.to.subtract(corner), this.fromAge, this.toAge,
                this.radius, this.height);
    }

    @Override
    public void write(Std140Writer out) {
        out.put(this.from)
                .put(this.fromAge)
                .put(this.to)
                .put(this.toAge)
                .put(this.radius)
                .put(this.height)
                .alignToStruct();
    }
}
