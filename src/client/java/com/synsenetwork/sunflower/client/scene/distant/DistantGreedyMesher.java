package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.GreedyMeshBuilder;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Joins the faces of one layer of a distant BLAS, like {@code GreedyMesher} does for a section. A cell of its grids
 * is one voxel, so faces of different voxel widths never share one. On the thread of its {@code DistantMesher}, whose
 * meshes its scratch space serves one after the other.
 */
final class DistantGreedyMesher {
    private final GreedyMeshBuilder builder = new GreedyMeshBuilder();
    /** The number of the grid for each direction, plane, voxel width and block of 16 by 16 cells of this mesh. */
    private final Long2IntOpenHashMap grids = new Long2IntOpenHashMap();

    DistantGreedyMesher() {
        this.grids.defaultReturnValue(-1);
    }

    /**
     * @param looks     the material of each face
     * @param quadCount how many of them are in the layer, which become its quads in their order
     */
    @Nullable GreedyMesh build(DistantSurface surface, @Nullable IntList faces, DistantMaterials.Material[] looks,
                               ChunkSectionLayer layer, int quadCount) {
        if (!this.builder.begin(quadCount)) {
            return null;
        }

        this.grids.clear();
        int quad = 0;
        for (int i = 0; i < looks.length; i++) {
            if (looks[i].layer() == layer) {
                this.place(surface, faces == null ? i : faces.getInt(i), quad++);
            }
        }
        return this.builder.finish();
    }

    /**
     * Only a side as high as its voxel and on the voxel grid goes into a cell. A top or bottom is as wide as its voxel
     * at any height, like that of water. Short sides join in rows with the same top and bottom.
     */
    private void place(DistantSurface surface, int index, int quad) {
        Direction direction = surface.direction(index);
        int size = surface.size(index);
        float low = surface.bottom(index);
        float high = surface.top(index);
        int bottom = (int) low;
        boolean isSide = direction.getAxis() != Direction.Axis.Y;
        if (isSide && (low != bottom || bottom % size != 0 || high != bottom + size)) {
            boolean alongX = direction.getAxis() == Direction.Axis.Z;
            int along = (alongX ? surface.x(index) : surface.z(index)) / size;
            boolean forward = direction == Direction.SOUTH || direction == Direction.WEST;
            int plane = alongX ? surface.z(index) : surface.x(index);
            if (direction == Direction.SOUTH || direction == Direction.EAST) {
                plane += size;
            }
            Direction.Axis rowAxis = alongX ? Direction.Axis.X : Direction.Axis.Z;
            Direction.Axis normalAxis = alongX ? Direction.Axis.Z : Direction.Axis.X;
            // The edge from corner 1 to 2 runs across the side. On the other winding use 3 to 0.
            GreedyMeshBuilder.Row row = new GreedyMeshBuilder.Row(rowAxis.ordinal(), normalAxis.ordinal(), plane,
                    forward ? low : high, forward ? high : low,
                    size, along / GreedyMesh.MAX_SIDE);
            this.builder.place(row, along % GreedyMesh.MAX_SIDE, quad, forward ? 1 : 3);
            return;
        }

        // Match DistantMesher.write: from vertex zero the first edge goes down a side, the last across it.
        // On the top and bottom those edges run along Z and X. Complementing reverses a whole row of cells.
        int x = surface.x(index) / size;
        int y = bottom / size;
        int z = surface.z(index) / size;
        int u;
        int v;
        switch (direction.getAxis()) {
            case Y -> {
                boolean isTop = direction.getStepY() > 0;
                u = isTop ? z : ~z;
                v = x;
                x /= GreedyMesh.MAX_SIDE;
                y = Float.floatToIntBits(isTop ? high : low);
                z /= GreedyMesh.MAX_SIDE;
            }
            case X -> {
                u = ~y;
                v = direction.getStepX() > 0 ? ~z : z;
                y = Math.floorDiv(y, GreedyMesh.MAX_SIDE);
                z /= GreedyMesh.MAX_SIDE;
            }
            case Z -> {
                u = ~y;
                v = direction.getStepZ() > 0 ? x : ~x;
                x /= GreedyMesh.MAX_SIDE;
                y = Math.floorDiv(y, GreedyMesh.MAX_SIDE);
            }
            default -> throw new AssertionError(direction);
        }

        // X and Z are within a 64-block tile. Keep all of signed Y, which is the height of a top or bottom to the
        // bit, six bits per horizontal axis, five for the voxel width (1 to 16) and three for the side. Border pieces
        // can be finer than the rest of the tile.
        long key = ((long) y << 20) | (x << 14) | (z << 8) | (size << 3) | direction.ordinal();
        int next = this.grids.size();
        int grid = this.grids.putIfAbsent(key, next);
        int mask = GreedyMesh.MAX_SIDE - 1;
        this.builder.place(grid < 0 ? next : grid, u & mask, v & mask, quad, 0);
    }
}
