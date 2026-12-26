package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.material.SpriteSummary;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A block that distant terrain leaves out, such as grass, a flower or a rail, as the color that it gives the ground
 * below. Without it, a field of lavender would turn green where full detail ends.
 *
 * @param share    how much of the ground it hides from someone who looks at it from afar
 * @param untinted average color of what the biome doesn't tint, as 0xRRGGBB, times its share of the block
 * @param tinted   the same of what it does
 */
record DistantCover(float share, int untinted, int tinted) {
    /** Square blocks of ground that one square block of upright leaves hides, seen from 15 degrees above. */
    private static final float UPRIGHT_SHARE = 2.4F;
    /** Of torches and the like, which leave the ground as it is. */
    private static final float MIN_SHARE = 0.02F;
    /** Quads that belong to a side of the block, or to none. */
    private static final Direction[] CULLINGS = Arrays.copyOf(Direction.values(), Direction.values().length + 1);

    /** Null for a block that hides next to nothing. Any thread. */
    static @Nullable DistantCover of(List<BlockStateModelPart> parts) {
        List<BakedQuad> quads = new ArrayList<>();
        float area = 0;
        float hidden = 0;
        for (BlockStateModelPart part : parts) {
            for (Direction culling : CULLINGS) {
                for (BakedQuad quad : part.getQuads(culling)) {
                    float quadArea = area(quad);
                    area += quadArea;
                    hidden += isUpright(quad) ? quadArea * UPRIGHT_SHARE : quadArea;
                    quads.add(quad);
                }
            }
        }
        // Leaves in front of each other hide the same ground.
        float share = 1 - (float) Math.exp(-hidden);
        if (share < MIN_SHARE) {
            return null;
        }

        float[] untinted = new float[3];
        float[] tinted = new float[3];
        for (BakedQuad quad : quads) {
            // The denser plants grow, the more they hide the stems of those behind them.
            SpriteSummary texture = DistantSide.summary(quad);
            int color = isUpright(quad) ? ARGB.srgbLerp(share, texture.color(), texture.tipColor()) : texture.color();
            float[] sum = quad.materialInfo().isTinted() ? tinted : untinted;
            float weight = area(quad) / area;
            sum[0] += ARGB.redFloat(color) * weight;
            sum[1] += ARGB.greenFloat(color) * weight;
            sum[2] += ARGB.blueFloat(color) * weight;
        }
        return new DistantCover(share, ARGB.colorFromFloat(0, untinted[0], untinted[1], untinted[2]),
                ARGB.colorFromFloat(0, tinted[0], tinted[1], tinted[2]));
    }

    /** Without holes, in square blocks. Leaves have a quad for either side, of which only one shows. */
    private static float area(BakedQuad quad) {
        return QuadBounds.of(quad).quadArea() * DistantSide.summary(quad).coverage() / 2;
    }

    private static boolean isUpright(BakedQuad quad) {
        return quad.direction().getAxis() != Direction.Axis.Y;
    }

    /**
     * The ground with this on it.
     *
     * @param ground average color of the ground
     * @param tint   what the biome tints this with
     */
    int over(int ground, int tint) {
        return ARGB.linearLerp(this.share, ground, ARGB.addRgb(this.untinted, ARGB.multiply(this.tinted, tint)));
    }
}
