package com.synsenetwork.sunflower.client.scene.distant;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Tile offsets around the camera's tile, nearest first. The distances and the widths on either side of every
 * border depend only on the radius and the detail, so a move can reuse them all.
 */
final class DistantRange {
    private static final int MAX_STEP = 16;

    /** Offsets and distance in blocks. */
    record Offset(int x, int z, int distance, DistantTile.Sampling sampling) {
    }

    final int radius;
    private final int detail;
    final List<Offset> offsets;

    /**
     * @param radius of all tiles in blocks
     * @param detail where voxels become 2 blocks wide, in blocks. Their width doubles again each time the distance does.
     */
    DistantRange(int radius, int detail) {
        this.radius = radius;
        this.detail = detail;
        int size = DistantTile.SIZE;
        int extent = radius + size / 2;
        int last = extent / size * size;
        List<Offset> offsets = new ArrayList<>();
        for (int x = -last; x <= last; x += size) {
            for (int z = -last; z <= last; z += size) {
                int distance = (int) Math.hypot(x, z);
                if (distance > extent) {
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

    boolean is(int radius, int detail) {
        return this.radius == radius && this.detail == detail;
    }

    private int neighbor(int x, int z, int step) {
        int distance = (int) Math.hypot(x, z);
        return distance > this.radius + DistantTile.SIZE / 2 ? step : this.step(distance);
    }

    private int step(int distance) {
        return Math.clamp(Integer.highestOneBit(2 * distance / this.detail), 1, MAX_STEP);
    }
}
