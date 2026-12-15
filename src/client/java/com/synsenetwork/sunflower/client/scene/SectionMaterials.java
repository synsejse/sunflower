package com.synsenetwork.sunflower.client.scene;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.synsenetwork.sunflower.client.mixin.BufferBuilderAccessor;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

/**
 * Which material each quad of a section has, in the order of its vertices. Vanilla's vertices have no room for it.
 * Filled by the worker that meshes the section, and read-only from then on.
 */
public final class SectionMaterials {
    /** Vanilla's results of meshing a section and the mesh they end up in, both of which implement it. */
    public interface Holder {
        /** {@code null} for a section that was meshed while ray tracing was off. */
        SectionMaterials sunflower$materials();

        void sunflower$setMaterials(SectionMaterials materials);
    }

    static final int ID_BYTES = Character.BYTES;

    private static final int INITIAL_QUADS = 256;
    private static final int VERTICES_PER_QUAD = 4;

    private static final class Layer {
        private char[] ids = new char[INITIAL_QUADS];
        private int quadCount;
    }

    private final Map<ChunkSectionLayer, Layer> layers = new EnumMap<>(ChunkSectionLayer.class);

    /** Gives a material to all quads that were added to the builders since the last call. */
    public void assign(Map<ChunkSectionLayer, BufferBuilder> builders, int material) {
        for (var entry : builders.entrySet()) {
            int quadCount = ((BufferBuilderAccessor) entry.getValue()).sunflower$vertexCount() / VERTICES_PER_QUAD;
            Layer layer = this.layers.computeIfAbsent(entry.getKey(), key -> new Layer());
            if (quadCount == layer.quadCount) {
                continue;
            }

            if (quadCount > layer.ids.length) {
                layer.ids = Arrays.copyOf(layer.ids, Math.max(quadCount, layer.ids.length * 2));
            }
            Arrays.fill(layer.ids, layer.quadCount, quadCount, (char) material);
            layer.quadCount = quadCount;
        }
    }

    int id(ChunkSectionLayer layer, int quad) {
        Layer ids = this.layers.get(layer);
        return ids != null && quad < ids.quadCount ? ids.ids[quad] : MaterialClassifier.UNKNOWN;
    }
}
