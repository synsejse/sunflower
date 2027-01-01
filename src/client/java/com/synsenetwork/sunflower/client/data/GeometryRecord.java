package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/**
 * {@code GeometryRecord} in {@code terrain.slang}, which finds the triangle that a ray has hit through it. There is one
 * for each geometry of a BLAS. What is an address may be 0 for none.
 *
 * @param vertices          the address of all vertices
 * @param previousPositions where the vertices were in the last frame, if they move
 * @param x                 the section's corner, relative to the camera, and 0 for dynamic geometry
 * @param textureIndex      in the {@code TextureTable}
 * @param flags             of {@link GeometryFlags}
 * @param material          of all quads, unless there are {@code materials}
 * @param materials         a {@link SurfaceMaterial} for each quad, in 16 bits
 * @param faceMap           which faces greedy meshing has joined, if any
 */
public record GeometryRecord(long vertices, long previousPositions, float x, float y, float z, int firstVertex,
                             ChunkSectionLayer layer, int textureIndex, int flags, SurfaceMaterial material,
                             long materials, long faceMap) implements ShaderStruct {
    public static final int SIZE_BYTES = 64;

    @Override
    public void write(Std140Writer out) {
        out.put(this.vertices)
                .put(this.previousPositions)
                .put(this.x).put(this.y).put(this.z)
                .put(this.firstVertex)
                .put(this.layer.ordinal())
                .put(this.textureIndex)
                .put(this.flags)
                .put(this.material.ordinal())
                .put(this.materials)
                .put(this.faceMap);
    }
}
