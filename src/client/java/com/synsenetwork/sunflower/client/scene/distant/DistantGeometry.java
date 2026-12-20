package com.synsenetwork.sunflower.client.scene.distant;

import com.synsenetwork.sunflower.client.scene.section.GreedyMesh;
import com.synsenetwork.sunflower.client.scene.section.SectionGeometry;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * The contents of one distant BLAS before they are uploaded, as {@link DistantMesher} made them: the vertices in the
 * section vertex format, then each layer's material IDs, then the face map of {@link #greedy} if there is one, as
 * {@link DistantMesh} describes them, and behind all of that the indices of joined faces, which only the build reads.
 * The worker hands the bytes to the render thread, which returns them to the pool after copying them into
 * the frame's upload pages. Only geometries that haven't been uploaded still own their bytes.
 *
 * @param section       null for a mesh of the whole tile
 * @param parts         the layers in the order of their vertices, all of them translucent or none
 * @param pages         vertices and material IDs, from zero to the limit of each page, in native byte order
 * @param indices       build indices in the same page layout, empty without a face map
 * @param uploadBytes   what stays on the GPU: everything but the indices of joined faces
 * @param faceMapOffset where the face map of {@code greedy} begins, in bytes
 * @param greedy        the joined faces of the one layer that has any, or null
 */
record DistantGeometry(@Nullable SectionPos section, List<Part> parts, ByteBuffer[] pages, ByteBuffer[] indices,
                       int uploadBytes, int faceMapOffset, @Nullable GreedyMesh greedy) {
    private static final int VERTICES_PER_QUAD = 4;
    static final int QUAD_BYTES = SectionGeometry.VERTEX_BYTES * VERTICES_PER_QUAD;

    /** Includes the face map copied straight from the greedy mesh and the build-only indices. */
    int stagingBytes() {
        return this.uploadBytes + (this.greedy != null ? this.greedy.indexBytes() : 0);
    }

    /**
     * One layer of the BLAS.
     *
     * @param firstVertex    its first vertex among all of the mesh
     * @param materialOffset where its 16-bit material IDs begin, in bytes
     */
    record Part(ChunkSectionLayer layer, int firstVertex, int quadCount, int materialOffset) {
    }
}
