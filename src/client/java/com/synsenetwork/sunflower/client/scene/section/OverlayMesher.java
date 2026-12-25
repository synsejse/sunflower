package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.QUAD_BYTES;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTEX_BYTES;
import static com.synsenetwork.sunflower.client.scene.section.SectionGeometry.VERTICES_PER_QUAD;

/**
 * Lifts quads that a block has right on top of others, such as the tinted grass on the sides of a grass block. Vanilla
 * draws them later in the same place, but rays would hit an arbitrary one of them.
 */
final class OverlayMesher {
    /** In blocks: too little to see, and less than rays keep away from the surface that they start on. */
    private static final float LAYER_SPACING = 5e-4F;
    /** In blocks, well below the spacing. */
    private static final float SAME_POSITION = 1e-4F;
    /** Both sides of a plant are in the same place too, but face away from each other. */
    private static final float SAME_NORMAL = 0.99F;

    /** The quads of one block that has some in the cutout layer, the only one with holes for what is below to show. */
    private record Run(int firstSolid, int endSolid, int firstCutout, int endCutout) {
    }

    private final List<Run> runs = new ArrayList<>();

    /** A single cutout quad without solid ones has nothing of its own block to lie on. */
    void addBlock(int firstSolid, int endSolid, int firstCutout, int endCutout) {
        if (endCutout > firstCutout && (endSolid > firstSolid || endCutout - firstCutout > 1)) {
            this.runs.add(new Run(firstSolid, endSolid, firstCutout, endCutout));
        }
    }

    /** Moves the vertices of a compiled section, whose quads must still be in the order that they were added. */
    void finish(Map<ChunkSectionLayer, MeshData> renderedLayers) {
        MeshData cutoutMesh = renderedLayers.get(ChunkSectionLayer.CUTOUT);
        if (cutoutMesh == null) {
            return;
        }

        ByteBuffer cutout = cutoutMesh.vertexBuffer();
        MeshData solidMesh = renderedLayers.get(ChunkSectionLayer.SOLID);
        ByteBuffer solid = solidMesh != null ? solidMesh.vertexBuffer() : null;
        for (Run run : this.runs) {
            // From the last one on, as those below still have to be where they were.
            for (int quad = run.endCutout - 1; quad >= run.firstCutout; quad--) {
                int quadsBelow = this.countCoplanar(cutout, quad, cutout, run.firstCutout, quad);
                if (solid != null) {
                    quadsBelow += this.countCoplanar(cutout, quad, solid, run.firstSolid, run.endSolid);
                }
                if (quadsBelow > 0) {
                    this.lift(cutout, quad, quadsBelow * LAYER_SPACING);
                }
            }
        }
    }

    /** How many of some quads lie in the same place as one and face the same way. */
    private int countCoplanar(ByteBuffer vertices, int quad, ByteBuffer others, int firstOther, int endOther) {
        int count = 0;
        for (int other = firstOther; other < endOther; other++) {
            if (this.hasSameCorners(vertices, quad, others, other)
                    && this.normal(vertices, quad).dot(this.normal(others, other)) > SAME_NORMAL) {
                count++;
            }
        }
        return count;
    }

    /** In any order, as models may turn either of them. */
    private boolean hasSameCorners(ByteBuffer vertices, int quad, ByteBuffer others, int other) {
        for (int i = 0; i < VERTICES_PER_QUAD; i++) {
            Vector3f corner = this.position(vertices, quad, i);
            boolean isShared = false;
            for (int j = 0; j < VERTICES_PER_QUAD && !isShared; j++) {
                isShared = corner.equals(this.position(others, other, j), SAME_POSITION);
            }
            if (!isShared) {
                return false;
            }
        }
        return true;
    }

    private void lift(ByteBuffer vertices, int quad, float distance) {
        Vector3f offset = this.normal(vertices, quad).mul(distance);
        for (int vertex = 0; vertex < VERTICES_PER_QUAD; vertex++) {
            Vector3f position = this.position(vertices, quad, vertex).add(offset);
            position.get(quad * QUAD_BYTES + vertex * VERTEX_BYTES, vertices);
        }
    }

    private Vector3f normal(ByteBuffer vertices, int quad) {
        Vector3f diagonal = this.position(vertices, quad, 2).sub(this.position(vertices, quad, 0));
        Vector3f otherDiagonal = this.position(vertices, quad, 3).sub(this.position(vertices, quad, 1));
        return diagonal.cross(otherDiagonal).normalize();
    }

    private Vector3f position(ByteBuffer vertices, int quad, int vertex) {
        return new Vector3f(quad * QUAD_BYTES + vertex * VERTEX_BYTES, vertices);
    }
}
