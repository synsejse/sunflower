package com.synsenetwork.sunflower.client.scene.distant;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Tile offsets around the camera's tile, nearest first. The distances and the widths on either side of every
 * border depend only on the radius, so a move can reuse them all.
 */
final class DistantRange {
    /** Double the voxel width each time the distance doubles, starting with 2 blocks at 256 blocks. */
    private static final int FINE_RANGE = 256;
    private static final int MAX_STEP = 16;

    /** Offsets and distance in blocks. */
    record Offset(int x, int z, int distance, DistantTile.Sampling sampling) {
    }

    final int radius;
    final List<Offset> offsets;

    DistantRange(int radius) {
        this.radius = radius;
        int size = DistantTile.SIZE;
        int extent = Math.ceilDiv(radius, size) * size;
        List<Offset> offsets = new ArrayList<>();
        for (int x = -extent; x <= radius; x += size) {
            for (int z = -extent; z <= radius; z += size) {
                int distance = (int) Math.hypot(x, z);
                if (distance > radius + size / 2) {
                    continue;
                }

                int step = this.step(distance);
                DistantTile.Sampling sampling = new DistantTile.Sampling(step,
                        this.neighbor(x - size, z, step), this.neighbor(x + size, z, step),
                        this.neighbor(x, z - size, step), this.neighbor(x, z + size, step));
                offsets.add(new Offset(x, z, distance, sampling));
            }
        }
        offsets.sort(Comparator.comparingInt(Offset::distance));
        this.offsets = List.copyOf(offsets);
    }

    private int neighbor(int x, int z, int step) {
        int distance = (int) Math.hypot(x, z);
        return x > this.radius || z > this.radius || distance > this.radius + DistantTile.SIZE / 2
                ? step : this.step(distance);
    }

    private int step(int distance) {
        return Math.clamp(Integer.highestOneBit(distance / (FINE_RANGE / 2)), 1, MAX_STEP);
    }
}
