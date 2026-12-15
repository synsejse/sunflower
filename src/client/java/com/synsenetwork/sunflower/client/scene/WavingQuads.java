package com.synsenetwork.sunflower.client.scene;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/**
 * How many quads at the end of each layer of a section move in the wind. Both {@code SectionCompiler.Results} and the
 * {@code CompiledSectionMesh} made from it implement it.
 */
public interface WavingQuads {
    int sunflower$wavingQuads(ChunkSectionLayer layer);

    void sunflower$setWavingQuads(ChunkSectionLayer layer, int count);
}
