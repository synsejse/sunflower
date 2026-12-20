package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.MeshData;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

/**
 * Joins the faces of whole blocks in the solid layer of one section, plane by plane and winding by winding. On the
 * mesh worker, once {@code FoliageMesher} has moved the waving quads to the end. Only the BLAS is built of the
 * rectangles, so vanilla's vertices stay as they are.
 */
final class GreedyMesher {
    private static final int AXES = 3;
    private static final int VERTICES = GreedyMesh.VERTICES_PER_QUAD;
    /** A section is as wide as a grid, so each of its planes is one. */
    private static final int SIDE = GreedyMesh.MAX_SIDE;
    private static final int PLANES_PER_WINDING = SIDE + 1;
    private static final int SECOND = AXES;
    private static final int THIRD = 2 * AXES;
    private static final int FOURTH = 3 * AXES;

    private final GreedyMeshBuilder builder = new GreedyMeshBuilder();
    private final int[] position = new int[VERTICES * AXES];

    /** @param wavingCount how many quads at the end of the layer move in the wind, and are left out */
    @Nullable GreedyMesh build(MeshData solid, int wavingCount) {
        int count = solid.drawState().vertexCount() / VERTICES - wavingCount;
        if (!this.builder.begin(count)) {
            return null;
        }

        ByteBuffer vertices = solid.vertexBuffer();
        for (int quad = 0; quad < count; quad++) {
            if (!this.place(vertices, quad)) {
                this.builder.single(quad);
            }
        }
        return this.builder.finish();
    }

    /** Only exact unit squares qualify. Reject even small offsets. */
    private boolean place(ByteBuffer vertices, int quad) {
        int[] p = this.position;
        for (int corner = 0; corner < VERTICES; corner++) {
            int offset = (quad * VERTICES + corner) * SectionGeometry.VERTEX_BYTES;
            for (int axis = 0; axis < AXES; axis++) {
                float value = vertices.getFloat(offset + axis * Float.BYTES);
                if (value != (int) value || value < 0 || value > SIDE) {
                    return false;
                }
                p[corner * AXES + axis] = (int) value;
            }
        }

        // Two perpendicular unit edges from vertex 0, with vertex 2 at their sum.
        int first = this.edgeAxis(SECOND);
        int last = this.edgeAxis(FOURTH);
        if (first < 0 || last < 0 || first == last) {
            return false;
        }
        for (int axis = 0; axis < AXES; axis++) {
            if (p[axis] + p[THIRD + axis] != p[SECOND + axis] + p[FOURTH + axis]) {
                return false;
            }
        }

        // Choose axes so the vertices always visit (0,0), (1,0), (1,1), (0,1), up to a rotation.
        int normal = 3 - first - last;
        int u = (normal + 1) % AXES;
        int v = (normal + 2) % AXES;
        boolean reverse = (first != u) ^ (p[SECOND + first] < p[first]) ^ (p[FOURTH + last] < p[last]);
        if (reverse) {
            int swap = u;
            u = v;
            v = swap;
        }
        int x = Math.min(p[u], p[THIRD + u]);
        int y = Math.min(p[v], p[THIRD + v]);
        int start = 0;
        while (p[start * AXES + u] != x || p[start * AXES + v] != y) {
            start++;
        }

        int grid = (normal * 2 + (reverse ? 1 : 0)) * PLANES_PER_WINDING + p[normal];
        this.builder.place(grid, x, y, quad, start);
        return true;
    }

    /** The axis of a unit edge from the first corner, or -1 for any other length or direction. */
    private int edgeAxis(int corner) {
        int result = -1;
        for (int axis = 0; axis < AXES; axis++) {
            int step = this.position[corner + axis] - this.position[axis];
            if (step == 0) {
                continue;
            }
            if (result >= 0 || Math.abs(step) != 1) {
                return -1;
            }
            result = axis;
        }
        return result;
    }
}
