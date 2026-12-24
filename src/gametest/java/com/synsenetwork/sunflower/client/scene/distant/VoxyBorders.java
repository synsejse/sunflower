package com.synsenetwork.sunflower.client.scene.distant;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

import java.util.Arrays;

/** Inspect saved faces before upload. A water wall under the surface can be invisible from directly overhead. */
public final class VoxyBorders {
    public void check(ClientLevel level) {
        this.checkRange();
        this.checkChanges();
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
                if (!Arrays.equals(DistantFace.of(split), DistantFace.of(source.read(tile, edge, null)))
                        || !Arrays.equals(DistantFace.of(pool), DistantFace.of(source.read(tile, same, split)))) {
                    throw new AssertionError("Reused faces differ at a change of voxel width");
                }
                DistantTile.Sampling wide = new DistantTile.Sampling(coarser, coarser, step, coarser, step);
                this.checkPool(source.read(tile, wide, split));
            }
        }
    }

    /** At 14 chunks, the outer tiles on both sides are exactly half a tile beyond the radius. */
    private void checkRange() {
        DistantRange range = new DistantRange(14 * 16, DistantTerrain.MIN_DETAIL_BLOCKS);
        for (int sign : new int[]{-1, 1}) {
            int edge = sign * 4 * DistantTile.SIZE;
            if (range.offsets.stream().noneMatch(offset -> offset.x() == edge && offset.z() == 0)
                    || range.offsets.stream().noneMatch(offset -> offset.x() == 0 && offset.z() == edge)) {
                throw new AssertionError("Missing distant tile at " + edge);
            }
        }
    }

    /** At a change of detail, a tile can depend on a coarse column only through the strip along one edge. */
    private void checkChanges() {
        for (int step : new int[]{4, 8, 16}) {
            int span = VoxyGrid.SECTION * step;
            VoxyWorld.Change change = new VoxyWorld.Change(-span, 0, step);
            DistantTile.Sampling same = new DistantTile.Sampling(step, step, step, step, step);
            DistantTile.Sampling border = new DistantTile.Sampling(step / 2, step, 1, 1, 1);
            int last = span - DistantTile.SIZE;
            if (!change.affects(new DistantTile(-DistantTile.SIZE, last), same)
                    || !change.affects(new DistantTile(0, last), border)
                    || !change.affects(new DistantTile(-DistantTile.SIZE, last), border)
                    || change.affects(new DistantTile(0, span), same)
                    || change.affects(new DistantTile(-span, 0), border)) {
                throw new AssertionError("Wrong dirty tiles at voxel width " + step);
            }
        }
    }

    private void checkPool(DistantSurface surface) {
        int water = 0;
        int bed = 0;
        for (DistantFace face : DistantFace.of(surface)) {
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
