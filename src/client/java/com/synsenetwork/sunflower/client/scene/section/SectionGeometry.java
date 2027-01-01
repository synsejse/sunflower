package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.synsenetwork.sunflower.client.data.GreedyMesh;
import com.synsenetwork.sunflower.client.data.QuadIndices;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.acceleration.BlasBatch;
import com.synsenetwork.sunflower.client.scene.section.SectionBlas.Kind;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.synsenetwork.sunflower.client.data.QuadIndices.VERTICES_PER_QUAD;

/**
 * Where vanilla uploaded a section's vertices. Valid until vanilla releases the mesh.
 *
 * @param layers      without entries for kinds that the section has none of
 * @param replacement whether the section already had a mesh, so deferring its rebuild would leave a hole
 */
public record SectionGeometry(BlockPos origin, Map<Kind, List<Layer>> layers, boolean replacement,
                       @Nullable SectionMaterials materials) {
    /** Growth steps for vanilla's separate terrain heaps. Only translucent faces need sorted indices. */
    public static final long VERTEX_HEAP_BYTES = 32L << 20;
    public static final long INDEX_HEAP_BYTES = 4L << 20;
    public static final int VERTEX_BYTES = DefaultVertexFormat.BLOCK.getVertexSize();
    public static final int QUAD_BYTES = VERTICES_PER_QUAD * VERTEX_BYTES;

    private static final int INDICES_PER_QUAD = 6;
    private static final int TRIANGLES_PER_QUAD = 2;

    /**
     * Quads of one chunk layer.
     *
     * @param firstVertex counted from the start of the buffer
     * @param firstQuad   counted within the layer
     */
    public record Layer(ChunkSectionLayer layer, long bufferAddress, int firstVertex, int firstQuad, int quadCount) {
        public long vertexAddress() {
            return this.bufferAddress + (long) this.firstVertex * VERTEX_BYTES;
        }

        public int triangleCount() {
            return this.quadCount * TRIANGLES_PER_QUAD;
        }

        public int vertexCount() {
            return this.quadCount * VERTICES_PER_QUAD;
        }

        /**
         * With joined faces if the layer can have some: two triangles per rectangle, whose corners are among all of
         * the layer's vertices.
         *
         * @param greedy        {@code null} if every quad has its own triangles
         * @param greedyIndices where {@code greedy} has written its indices
         */
        public BlasBatch.Geometry triangles(@Nullable GreedyMesh greedy, long greedyIndices, QuadIndexBuffer indices) {
            if (greedy == null || !GreedyMesh.LAYERS.contains(this.layer)) {
                return this.triangles(indices);
            }
            return new BlasBatch.Geometry(this.layer, this.vertexAddress(), this.vertexCount(),
                    greedy.quadCount * TRIANGLES_PER_QUAD, greedyIndices, greedy.format.type);
        }

        public BlasBatch.Geometry triangles(QuadIndexBuffer indices) {
            QuadIndices format = QuadIndices.forQuads(this.quadCount);
            return new BlasBatch.Geometry(this.layer, this.vertexAddress(), this.vertexCount(), this.triangleCount(),
                    indices.address(format, this.quadCount), format.type);
        }
    }

    /** Reads the slices of an uploaded mesh. Requires vanilla's upload lock, held when meshes are set. */
    static SectionGeometry of(Gpu gpu, SectionRenderDispatcher dispatcher, CompiledSectionMesh mesh,
                              BlockPos origin, boolean replacement) {
        SectionMaterials materials = ((SectionMaterials.Holder) mesh).sunflower$takeMaterials();
        Map<Kind, List<Layer>> layers = new EnumMap<>(Kind.class);

        for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
            SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
            SectionRenderDispatcher.RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (draw == null || slice == null || draw.indexCount() == 0) {
                continue;
            }

            long bufferAddress = gpu.bufferAddress(slice.vertexBuffer());
            int firstVertex = Math.toIntExact(slice.vertexBufferOffset() / VERTEX_BYTES);
            int quadCount = draw.indexCount() / INDICES_PER_QUAD;

            // FoliageMesher has moved what waves to the end.
            int wavingQuads = materials != null ? materials.wavingCount(layer) : 0;
            int stillQuads = quadCount - wavingQuads;
            if (wavingQuads > 0) {
                layers.computeIfAbsent(Kind.WAVING, key -> new ArrayList<>())
                        .add(new Layer(layer, bufferAddress, firstVertex + stillQuads * VERTICES_PER_QUAD, stillQuads,
                                wavingQuads));
            }
            if (stillQuads > 0) {
                layers.computeIfAbsent(layer.translucent() ? Kind.TRANSLUCENT : Kind.STILL, key -> new ArrayList<>())
                        .add(new Layer(layer, bufferAddress, firstVertex, 0, stillQuads));
            }
        }

        return new SectionGeometry(origin.immutable(), layers, replacement, materials);
    }
}
