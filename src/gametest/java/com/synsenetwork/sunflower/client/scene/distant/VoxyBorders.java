package com.synsenetwork.sunflower.client.scene.distant;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

import java.util.Arrays;

/** Inspect saved faces before upload. A water wall under the surface can be invisible from directly overhead. */
public final class VoxyBorders {
    public void check(ClientLevel level) {
        try (VoxyWorld source = new VoxyWorld(level, ChunkPos.ZERO, 0)) {
            for (int step : new int[]{1, 2, 4, 8}) {
                int coarser = step * 2;
                DistantTile tile = new DistantTile(0, -128);
                DistantTile.Sampling same = new DistantTile.Sampling(step, step, step, step, step);
                DistantSurface pool = source.read(tile, same, null);
                this.checkPool(pool);

                // Pieces at the border can shift every later face. Compare both reads with a fresh one.
                DistantTile.Sampling edge = new DistantTile.Sampling(step, step, coarser, step, coarser);
                DistantSurface split = source.read(tile, edge, pool);
                this.checkPool(split);
                if (!Arrays.equals(split.faces(), source.read(tile, edge, null).faces())
                        || !Arrays.equals(pool.faces(), source.read(tile, same, split).faces())) {
                    throw new AssertionError("Reused faces differ at a change of voxel width");
                }
                DistantTile.Sampling wide = new DistantTile.Sampling(coarser, coarser, step, coarser, step);
                this.checkPool(source.read(tile, wide, split));
            }
        }
    }

    private void checkPool(DistantSurface surface) {
        int water = 0;
        int bed = 0;
        for (DistantFace face : surface.faces()) {
            if (face.x() < 48 || face.z() < 48) {
                continue;
            }
            if (face.direction() == Direction.UP && face.top() == 48 && face.state().is(Blocks.STONE)) {
                bed += face.size() * face.size();
            }
            if (face.bottom() < 48 || face.bottom() >= 64 || !face.state().is(Blocks.WATER)) {
                continue;
            }
            if (face.direction() == Direction.UP) {
                if (face.top() != 63 - 1.0F / 9) {
                    throw new AssertionError("Uneven sea level at step " + surface.step() + ": " + face);
                }
                water += face.size() * face.size();
            }
            if (face.direction() == Direction.EAST && face.x() + face.size() == DistantTile.SIZE
                    || face.direction() == Direction.SOUTH && face.z() + face.size() == DistantTile.SIZE) {
                throw new AssertionError("Internal water face at step " + surface.step() + ": " + face);
            }
        }
        // The single-block stone lining is thinner than a coarse voxel.
        if (surface.step() == 1 && bed != 16 * 16) {
            throw new AssertionError("Expected 256 blocks of riverbed beneath the canopy, got " + bed);
        }
        if (water != 16 * 16) {
            throw new AssertionError("Expected 256 blocks of water at step " + surface.step() + ", got " + water);
        }
    }
}
