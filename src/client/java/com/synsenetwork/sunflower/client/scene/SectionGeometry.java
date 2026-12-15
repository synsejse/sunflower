package com.synsenetwork.sunflower.client.scene;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.synsenetwork.sunflower.client.vk.VkContext;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Where vanilla put a section's vertices. That stays true until vanilla releases the mesh.
 *
 * @param replacement whether the section had a mesh before, so that waiting for the build would show a hole
 */
record SectionGeometry(BlockPos origin, List<Layer> opaque, List<Layer> translucent, boolean replacement) {
    static final int VERTEX_SIZE = DefaultVertexFormat.BLOCK.getVertexSize();

    /** The quads of one chunk layer; {@code firstVertex} counts from the start of the buffer. */
    record Layer(ChunkSectionLayer layer, long bufferAddress, int firstVertex, int quadCount) {
        long vertexAddress() {
            return this.bufferAddress + (long) this.firstVertex * VERTEX_SIZE;
        }

        int triangleCount() {
            return this.quadCount * 2;
        }

        int vertexCount() {
            return this.quadCount * 4;
        }
    }

    /** Reads the slices of an uploaded mesh. Needs the dispatcher's lock, which vanilla holds while uploading. */
    static SectionGeometry of(VkContext ctx, SectionRenderDispatcher dispatcher, SectionMesh mesh, BlockPos origin,
                              boolean replacement) {
        List<Layer> opaque = new ArrayList<>(2);
        List<Layer> translucent = new ArrayList<>(1);
        for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
            SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
            var slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (draw == null || slice == null || draw.indexCount() == 0) {
                continue;
            }
            long bufferAddress = ctx.bufferAddress(((VulkanGpuBuffer) slice.vertexBuffer()).vkBuffer());
            int firstVertex = Math.toIntExact(slice.vertexBufferOffset() / VERTEX_SIZE);
            (layer.translucent() ? translucent : opaque)
                    .add(new Layer(layer, bufferAddress, firstVertex, draw.indexCount() / 6));
        }
        return new SectionGeometry(origin.immutable(), opaque, translucent, replacement);
    }
}
