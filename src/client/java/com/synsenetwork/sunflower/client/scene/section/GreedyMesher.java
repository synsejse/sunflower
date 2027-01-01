package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.MeshData;
import com.synsenetwork.sunflower.client.data.GreedyMesh;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

import static com.synsenetwork.sunflower.client.data.QuadIndices.VERTICES_PER_QUAD;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTEX_BYTES;

/**
 * Joins matching rectangular faces in one layer of a section, plane by plane and winding by winding. The tops of slabs,
 * paths and still water are as wide as a block too. Their sides only join along one axis. On the mesh worker,
 * once {@code FoliageMesher} has moved the waving quads to the end. Only the BLAS is built of the rectangles, so
 * vanilla's vertices stay as they are. The section buffer pack lends its scratch space to one worker at a time.
 */
public final class GreedyMesher {
    /** Implemented by Minecraft's section buffer packs, both pooled and synchronous. */
    public interface Holder {
        GreedyMesher sunflower$greedyMesher();
    }

    private static final int AXES = 3;
    /** A section is as wide as a grid, so each of its planes is one. */
    private static final int SIDE = GreedyMesh.MAX_SIDE;
    private static final int PLANES_PER_WINDING = SIDE + 1;
    private static final int WINDINGS = 2 * AXES;
    private static final int NO_GRID = -1;
    private static final int SECOND = AXES;
    private static final int THIRD = 2 * AXES;
    private static final int FOURTH = 3 * AXES;

    private final GreedyMeshBuilder builder = new GreedyMeshBuilder();
    /** Of the four corners, in blocks relative to the section. */
    private final float[] position = new float[VERTICES_PER_QUAD * AXES];
    /** The number of the grid for each winding and plane between those of the block grid, behind all of theirs. */
    private final Long2IntOpenHashMap gridsBetween = new Long2IntOpenHashMap();

    private GreedyMesher() {
        this.gridsBetween.defaultReturnValue(NO_GRID);
    }

    /** Retain room for up to six faces per block. A more detailed layer can grow freely for that build. */
    public static GreedyMesher forSection(@Nullable GreedyMesher previous) {
        if (previous == null || !previous.builder.fitsSection(WINDINGS * SIDE * SIDE * SIDE)) {
            return new GreedyMesher();
        }
        previous.builder.beginSection();
        return previous;
    }

    /** @param wavingCount how many quads at the end of the layer move in the wind, and are left out */
    @Nullable GreedyMesh build(MeshData layer, int wavingCount) {
        int count = layer.drawState().vertexCount() / VERTICES_PER_QUAD - wavingCount;
        if (!this.builder.begin(count)) {
            return null;
        }

        this.gridsBetween.clear();
        ByteBuffer vertices = layer.vertexBuffer();
        for (int quad = 0; quad < count; quad++) {
            if (!this.place(vertices, quad)) {
                this.builder.single(quad);
            }
        }
        return this.builder.finish();
    }

    /** Require an exact rectangle, with at least one edge spanning a block on the grid. */
    private boolean place(ByteBuffer vertices, int quad) {
        float[] p = this.position;
        for (int corner = 0; corner < VERTICES_PER_QUAD; corner++) {
            int offset = (quad * VERTICES_PER_QUAD + corner) * VERTEX_BYTES;
            for (int axis = 0; axis < AXES; axis++) {
                p[corner * AXES + axis] = vertices.getFloat(offset + axis * Float.BYTES);
            }
        }

        int first = this.edgeAxis(SECOND);
        int last = this.edgeAxis(FOURTH);
        if (first < 0 || last < 0 || first == last) {
            return false;
        }
        int normal = 3 - first - last;
        if (p[THIRD + first] != p[SECOND + first] || p[THIRD + last] != p[FOURTH + last]
                || p[THIRD + normal] != p[normal]) {
            return false;
        }

        boolean fullFirst = this.spansBlock(first);
        boolean fullLast = this.spansBlock(last);
        if (!fullFirst && !fullLast) {
            return false;
        }
        if (!fullFirst || !fullLast) {
            int along = fullFirst ? first : last;
            int across = fullFirst ? last : first;
            // Rotate the corners until the first edge points along the row, in increasing coordinates.
            boolean forward = p[THIRD + along] > p[along];
            int corner = fullFirst ? (forward ? 0 : 2) : (forward ? 1 : 3);
            int start = corner * AXES;
            int end = ((corner + 3) % VERTICES_PER_QUAD) * AXES;
            GreedyMeshBuilder.Row row = new GreedyMeshBuilder.Row(
                    along, normal, p[normal], p[start + across], p[end + across], 1, 0);
            this.builder.place(row, (int) p[start + along], quad, corner);
            return true;
        }

        // Choose axes so the vertices always visit (0,0), (1,0), (1,1), (0,1), up to a rotation. A face between the
        // planes of the grid has no edge along that axis, which leaves it as the normal.
        int u = (normal + 1) % AXES;
        int v = (normal + 2) % AXES;
        boolean reverse = (first != u) ^ (p[SECOND + first] < p[first]) ^ (p[FOURTH + last] < p[last]);
        if (reverse) {
            int swap = u;
            u = v;
            v = swap;
        }
        int x = (int) Math.min(p[u], p[THIRD + u]);
        int y = (int) Math.min(p[v], p[THIRD + v]);
        int start = 0;
        while (p[start * AXES + u] != x || p[start * AXES + v] != y) {
            start++;
        }

        int winding = normal * 2 + (reverse ? 1 : 0);
        float plane = p[normal];
        int grid = plane == (int) plane && plane >= 0 && plane <= SIDE
                ? winding * PLANES_PER_WINDING + (int) plane
                : this.gridBetween(winding, plane);
        this.builder.place(grid, x, y, quad, start);
        return true;
    }

    /** @param plane where along the normal the faces of the grid lie, which they have to agree on to the bit */
    private int gridBetween(int winding, float plane) {
        long key = (long) winding << Integer.SIZE | Integer.toUnsignedLong(Float.floatToIntBits(plane));
        int next = WINDINGS * PLANES_PER_WINDING + this.gridsBetween.size();
        int grid = this.gridsBetween.putIfAbsent(key, next);
        return grid == NO_GRID ? next : grid;
    }

    private boolean spansBlock(int axis) {
        float low = Math.min(this.position[axis], this.position[THIRD + axis]);
        float high = Math.max(this.position[axis], this.position[THIRD + axis]);
        return low >= 0 && low == (int) low && high <= SIDE && high == low + 1;
    }

    /** The axis of an edge from the first corner, or -1 for a diagonal or a collapsed edge. */
    private int edgeAxis(int corner) {
        int result = -1;
        for (int axis = 0; axis < AXES; axis++) {
            if (this.position[corner + axis] == this.position[axis]) {
                continue;
            }
            if (result >= 0) {
                return -1;
            }
            result = axis;
        }
        return result;
    }
}
