package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.material.SpriteSummary;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * What the side of a block shows from afar.
 *
 * @param quad      the one that covers most of the side
 * @param hasFringe whether something hangs over the side from the top that has the color of the biome, as grass does
 */
record DistantSide(BakedQuad quad, boolean hasFringe) {
    /** How far down a side what hangs over from the top may reach. */
    private static final float MAX_FRINGE_HEIGHT = 0.5F;

    /** Null for a side without quads. Any thread. */
    static @Nullable DistantSide of(List<BlockStateModelPart> parts, Direction direction) {
        // A side's own quads come first, then those inside the block that face the same way, as panes have. The cones
        // that some mods lay over leaves have a quad as large as that of the leaves, but it is mostly empty.
        BakedQuad largest = null;
        float largestArea = 0;
        boolean hasFringe = false;
        for (BlockStateModelPart part : parts) {
            for (Direction culling : new Direction[]{direction, null}) {
                for (BakedQuad quad : part.getQuads(culling)) {
                    if (quad.direction() != direction) {
                        continue;
                    }
                    SpriteSummary texture = summary(quad);
                    float area = QuadBounds.of(quad).area(direction.getAxis()) * texture.coverage();
                    if (area > largestArea) {
                        largest = quad;
                        largestArea = area;
                    }
                    hasFringe |= quad.materialInfo().isTinted() && texture.minY() == 0
                            && texture.maxY() <= MAX_FRINGE_HEIGHT;
                }
            }
        }
        return largest == null ? null : new DistantSide(largest, hasFringe && direction.getAxis().isHorizontal());
    }

    static SpriteSummary summary(BakedQuad quad) {
        return ((SpriteSummary.Holder) quad.materialInfo().sprite().contents()).sunflower$summary();
    }
}
