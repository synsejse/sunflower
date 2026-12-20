package com.synsenetwork.sunflower.client.scene.section;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.synsenetwork.sunflower.client.mixin.blaze3d.vertex.BufferBuilderAccessor;
import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.Map;

/**
 * Which {@link SurfaceMaterial} each quad of a section has, in the order of its vertices, how many quads at the end
 * of each layer move in the wind, and which faces greedy meshing has joined. Vanilla's vertices have no room for it.
 * Filled by the worker that meshes the section, and read-only from then on.
 */
public final class SectionMaterials {
    /** Vanilla's results of meshing a section and the mesh they end up in, both of which implement it. */
    public interface Holder {
        /**
         * Transfers ownership once, from the results to the mesh and then to the queued BLAS build.
         * Returns {@code null} for sections meshed while tracing was off.
         */
        @Nullable SectionMaterials sunflower$takeMaterials();

        void sunflower$setMaterials(@Nullable SectionMaterials materials);
    }

    static final int ID_BYTES = Character.BYTES;

    private static final SurfaceMaterial[] MATERIALS = SurfaceMaterial.values();
    private static final int INITIAL_QUADS = 256;
    private static final int VERTICES_PER_QUAD = 4;

    private static final class Layer {
        private char[] ids = new char[INITIAL_QUADS];
        private int quadCount;
        private int wavingCount;
    }

    private final Map<ChunkSectionLayer, Layer> layers = new EnumMap<>(ChunkSectionLayer.class);

    /**
     * What {@code GreedyMesher} made of the one layer in each kind of BLAS whose faces it joins. Kept for as long as
     * the mesh, as every BLAS that is built of it needs it again.
     */
    private final Map<SectionBlas.Kind, GreedyMesh> greedyMeshes = new EnumMap<>(SectionBlas.Kind.class);

    void setGreedyMesh(SectionBlas.Kind kind, GreedyMesh greedyMesh) {
        this.greedyMeshes.put(kind, greedyMesh);
    }

    /** {@code null} if none of the faces in this BLAS are joined, as of those that move in the wind. */
    @Nullable GreedyMesh greedyMesh(SectionBlas.Kind kind) {
        return this.greedyMeshes.get(kind);
    }

    /** Gives a material to all quads that were added to the builders since the last call. */
    void assign(Map<ChunkSectionLayer, BufferBuilder> builders, SurfaceMaterial material) {
        for (Map.Entry<ChunkSectionLayer, BufferBuilder> entry : builders.entrySet()) {
            int quadCount = ((BufferBuilderAccessor) entry.getValue()).sunflower$vertexCount() / VERTICES_PER_QUAD;
            Layer layer = this.layers.computeIfAbsent(entry.getKey(), key -> new Layer());
            if (quadCount == layer.quadCount) {
                continue;
            }

            if (quadCount > layer.ids.length) {
                layer.ids = Arrays.copyOf(layer.ids, Math.max(quadCount, layer.ids.length * 2));
            }
            Arrays.fill(layer.ids, layer.quadCount, quadCount, (char) material.ordinal());
            layer.quadCount = quadCount;
        }
    }

    /** Follows {@code FoliageMesher} in moving waving quads to the end of a layer. */
    public void moveToEnd(ChunkSectionLayer layerKey, BitSet waving, int quadCount) {
        Layer layer = this.layers.get(layerKey);
        int wavingCount = waving.cardinality();
        layer.wavingCount = wavingCount;
        if (wavingCount == 0 || wavingCount == quadCount) {
            return;
        }

        int limit = Math.min(quadCount, layer.quadCount);
        char[] moved = new char[wavingCount];
        int nextMoved = 0;
        int nextStill = waving.nextSetBit(0);
        for (int quad = nextStill; quad < limit; quad++) {
            if (waving.get(quad)) {
                moved[nextMoved++] = layer.ids[quad];
            } else {
                layer.ids[nextStill++] = layer.ids[quad];
            }
        }
        System.arraycopy(moved, 0, layer.ids, nextStill, nextMoved);
    }

    int wavingCount(ChunkSectionLayer layerKey) {
        Layer layer = this.layers.get(layerKey);
        return layer != null ? layer.wavingCount : 0;
    }

    /** The one material of these quads, or null if they need an ID each. Still and waving ranges may differ. */
    @Nullable SurfaceMaterial sharedMaterial(SectionGeometry.Layer layer) {
        int first = layer.firstQuad();
        int id = this.id(layer.layer(), first);
        for (int i = first + 1; i < first + layer.quadCount(); i++) {
            if (this.id(layer.layer(), i) != id) {
                return null;
            }
        }
        return MATERIALS[id];
    }

    /** Its {@link SurfaceMaterial}'s ordinal. */
    int id(ChunkSectionLayer layer, int quad) {
        Layer ids = this.layers.get(layer);
        return ids != null && quad < ids.quadCount ? ids.ids[quad] : SurfaceMaterial.UNKNOWN.ordinal();
    }
}
