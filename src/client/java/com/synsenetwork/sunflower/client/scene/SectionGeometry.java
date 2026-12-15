package com.synsenetwork.sunflower.client.scene;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Where vanilla uploaded a section's vertices. Valid until vanilla releases the mesh.
 *
 * @param waving      the part of the opaque layers that moves in the wind, at rest
 * @param replacement whether the section already had a mesh, so deferring its rebuild would leave a hole
 */
record SectionGeometry(BlockPos origin, List<Layer> opaque, List<Layer> waving, List<Layer> translucent,
                       boolean replacement, @Nullable SectionMaterials materials) {
    static final int VERTEX_BYTES = DefaultVertexFormat.BLOCK.getVertexSize();

    private static final int INDICES_PER_QUAD = 6;
    private static final int TRIANGLES_PER_QUAD = 2;
    private static final int VERTICES_PER_QUAD = 4;

    /** The quads of one chunk layer; {@code firstVertex} counts from the start of the buffer, {@code firstQuad} within the layer. */
    record Layer(ChunkSectionLayer layer, long bufferAddress, int firstVertex, int firstQuad, int quadCount) {
        long vertexAddress() {
            return this.bufferAddress + (long) this.firstVertex * VERTEX_BYTES;
        }

        int triangleCount() {
            return this.quadCount * TRIANGLES_PER_QUAD;
        }

        int vertexCount() {
            return this.quadCount * VERTICES_PER_QUAD;
        }
    }

    /** Reads the slices of an uploaded mesh. Requires vanilla's upload lock, held when meshes are set. */
    static SectionGeometry of(VkContext ctx, SectionRenderDispatcher dispatcher, CompiledSectionMesh mesh,
                              BlockPos origin, boolean replacement) {
        List<Layer> opaque = new ArrayList<>(2);
        List<Layer> waving = new ArrayList<>(1);
        List<Layer> translucent = new ArrayList<>(1);

        for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
            SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
            var slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (draw == null || slice == null || draw.indexCount() == 0) {
                continue;
            }

            long bufferAddress = ctx.bufferAddress(((VulkanGpuBuffer) slice.vertexBuffer()).vkBuffer());
            int firstVertex = Math.toIntExact(slice.vertexBufferOffset() / VERTEX_BYTES);
            int quadCount = draw.indexCount() / INDICES_PER_QUAD;

            // --- Milestone #7 ---
            // FoliageMesher has moved what waves to the end.
            int wavingQuads = mesh instanceof WavingQuads counts ? counts.sunflower$wavingQuads(layer) : 0;
            int stillQuads = quadCount - wavingQuads;
            if (wavingQuads > 0) {
                waving.add(new Layer(layer, bufferAddress, firstVertex + stillQuads * VERTICES_PER_QUAD, stillQuads,
                        wavingQuads));
            }
            if (stillQuads > 0) {
                (layer.translucent() ? translucent : opaque)
                        .add(new Layer(layer, bufferAddress, firstVertex, 0, stillQuads));
            }
            // --- Milestone #7 end ---
        }

        SectionMaterials materials = ((SectionMaterials.Holder) mesh).sunflower$materials();
        return new SectionGeometry(origin.immutable(), opaque, waving, translucent, replacement, materials);
    }
}
