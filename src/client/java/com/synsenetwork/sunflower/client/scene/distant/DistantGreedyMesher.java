package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.GreedyMeshBuilder;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Joins the faces of one layer of a distant BLAS, like {@code GreedyMesher} does for a section. A cell of its grids
 * is one voxel, so faces of different voxel widths never share one. On the render thread, as the render layers come
 * from {@code DistantMaterials}. Its scratch space serves one mesh after the other.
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
    @Nullable GreedyMesh build(List<DistantFace> faces, DistantMaterials.Material[] looks, ChunkSectionLayer layer,
                               int quadCount) {
        if (!this.builder.begin(quadCount)) {
            return null;
        }

        this.grids.clear();
        int quad = 0;
        for (int i = 0; i < looks.length; i++) {
            if (looks[i].layer() == layer) {
                this.place(faces.get(i), quad++);
            }
        }
        return this.builder.finish();
    }

    /**
     * Only a side as high as its voxel and on the voxel grid goes into a cell. A top or bottom is as wide as its voxel
     * at any height, like that of water. Short sides join in rows with the same top and bottom.
     */
    private void place(DistantFace face, int quad) {
        int size = face.size();
        int bottom = (int) face.bottom();
        boolean isSide = face.direction().getAxis() != Direction.Axis.Y;
        if (isSide && (face.bottom() != bottom || bottom % size != 0 || face.top() != bottom + size)) {
            boolean alongX = face.direction().getAxis() == Direction.Axis.Z;
            int along = (alongX ? face.x() : face.z()) / size;
            boolean forward = face.direction() == Direction.SOUTH || face.direction() == Direction.WEST;
            int plane = alongX ? face.z() : face.x();
            if (face.direction() == Direction.SOUTH || face.direction() == Direction.EAST) {
                plane += size;
            }
            Direction.Axis rowAxis = alongX ? Direction.Axis.X : Direction.Axis.Z;
            Direction.Axis normalAxis = alongX ? Direction.Axis.Z : Direction.Axis.X;
            // The edge from corner 1 to 2 runs across the side. On the other winding use 3 to 0.
            GreedyMeshBuilder.Row row = new GreedyMeshBuilder.Row(rowAxis.ordinal(), normalAxis.ordinal(), plane,
                    forward ? face.bottom() : face.top(), forward ? face.top() : face.bottom(),
                    size, along / GreedyMesh.MAX_SIDE);
            this.builder.place(row, along % GreedyMesh.MAX_SIDE, quad, forward ? 1 : 3);
            return;
        }

        // Match DistantMeshBuilder.write: from vertex zero the first edge goes down a side, the last across it.
        // On the top and bottom those edges run along Z and X. Complementing reverses a whole row of cells.
        int x = face.x() / size;
        int y = bottom / size;
        int z = face.z() / size;
        int u;
        int v;
        switch (face.direction().getAxis()) {
            case Y -> {
                boolean isTop = face.direction().getStepY() > 0;
                u = isTop ? z : ~z;
                v = x;
                x /= GreedyMesh.MAX_SIDE;
                y = Float.floatToIntBits(isTop ? face.top() : face.bottom());
                z /= GreedyMesh.MAX_SIDE;
            }
            case X -> {
                u = ~y;
                v = face.direction().getStepX() > 0 ? ~z : z;
                y = Math.floorDiv(y, GreedyMesh.MAX_SIDE);
                z /= GreedyMesh.MAX_SIDE;
            }
            case Z -> {
                u = ~y;
                v = face.direction().getStepZ() > 0 ? x : ~x;
                x /= GreedyMesh.MAX_SIDE;
                y = Math.floorDiv(y, GreedyMesh.MAX_SIDE);
            }
            default -> throw new AssertionError(face.direction());
        }

        // X and Z are within a 64-block tile. Keep all of signed Y, which is the height of a top or bottom to the
        // bit, six bits per horizontal axis, five for the voxel width (1 to 16) and three for the side. Border pieces
        // can be finer than the rest of the tile.
        long key = ((long) y << 20) | (x << 14) | (z << 8) | (size << 3) | face.direction().ordinal();
        int next = this.grids.size();
        int grid = this.grids.putIfAbsent(key, next);
        int mask = GreedyMesh.MAX_SIDE - 1;
        this.builder.place(grid < 0 ? next : grid, u & mask, v & mask, quad, 0);
    }
}
