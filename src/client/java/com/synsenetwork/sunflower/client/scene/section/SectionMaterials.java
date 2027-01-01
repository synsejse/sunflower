package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.data.GreedyMesh;
import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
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

    /** One material until a second appears. Partitioning foliage can leave either range uniform again. */
    private static final class Layer {
        private @Nullable SurfaceMaterial shared;
        private @Nullable SurfaceMaterial waving;
        private char @Nullable [] ids;
        private int quadCount;
        private int wavingCount;

        private Layer(SurfaceMaterial material) {
            this.shared = material;
        }

        private @Nullable SurfaceMaterial sharedIn(int first, int end) {
            char id = this.ids[first];
            for (int i = first + 1; i < end; i++) {
                if (this.ids[i] != id) {
                    return null;
                }
            }
            return MATERIALS[id];
        }
    }

    private final Map<ChunkSectionLayer, Layer> layers = new EnumMap<>(ChunkSectionLayer.class);

    /** Joined faces travel with the material IDs to the pending BLAS build. */
    private final Map<SectionBlas.Kind, GreedyMesh> greedyMeshes = new EnumMap<>(SectionBlas.Kind.class);

    void setGreedyMesh(SectionBlas.Kind kind, GreedyMesh greedyMesh) {
        this.greedyMeshes.put(kind, greedyMesh);
    }

    /** {@code null} if none of the faces in this BLAS are joined, as of those that move in the wind. */
    @Nullable GreedyMesh greedyMesh(SectionBlas.Kind kind) {
        return this.greedyMeshes.get(kind);
    }

    /** The next fluid or model starts where the previous one finished. */
    int quadCount(ChunkSectionLayer key) {
        Layer layer = this.layers.get(key);
        return layer == null ? 0 : layer.quadCount;
    }

    void assign(ChunkSectionLayer key, int endQuad, SurfaceMaterial material) {
        Layer layer = this.layers.get(key);
        if (layer == null) {
            layer = new Layer(material);
            this.layers.put(key, layer);
        }

        if (layer.shared != material) {
            if (layer.ids == null) {
                layer.ids = new char[Math.max(INITIAL_QUADS, endQuad)];
                Arrays.fill(layer.ids, 0, layer.quadCount, (char) layer.shared.ordinal());
                layer.shared = null;
            } else if (endQuad > layer.ids.length) {
                layer.ids = Arrays.copyOf(layer.ids, Math.max(endQuad, layer.ids.length * 2));
            }
            Arrays.fill(layer.ids, layer.quadCount, endQuad, (char) material.ordinal());
        }
        layer.quadCount = endQuad;
    }

    /** Follows {@code FoliageMesher} in moving waving quads to the end of a layer. */
    public void moveToEnd(ChunkSectionLayer layerKey, BitSet waving, int quadCount) {
        Layer layer = this.layers.get(layerKey);
        int wavingCount = waving.cardinality();
        layer.wavingCount = wavingCount;
        if (wavingCount == 0 || wavingCount == quadCount) {
            return;
        }
        if (layer.ids == null) {
            layer.waving = layer.shared;
            return;
        }

        char[] moved = new char[wavingCount];
        int nextMoved = 0;
        int nextStill = waving.nextSetBit(0);
        for (int quad = nextStill; quad < quadCount; quad++) {
            if (waving.get(quad)) {
                moved[nextMoved++] = layer.ids[quad];
            } else {
                layer.ids[nextStill++] = layer.ids[quad];
            }
        }
        System.arraycopy(moved, 0, layer.ids, nextStill, nextMoved);
        layer.shared = layer.sharedIn(0, nextStill);
        layer.waving = layer.sharedIn(nextStill, quadCount);
        if (layer.shared != null && layer.waving != null) {
            layer.ids = null;
        }
    }

    int wavingCount(ChunkSectionLayer layerKey) {
        Layer layer = this.layers.get(layerKey);
        return layer != null ? layer.wavingCount : 0;
    }

    /** The one material of these quads, or null if they need an ID each. Still and waving ranges may differ. */
    @Nullable SurfaceMaterial sharedMaterial(SectionGeometry.Layer range) {
        Layer layer = this.layers.get(range.layer());
        if (layer == null) {
            return SurfaceMaterial.UNKNOWN;
        }
        return range.firstQuad() == 0 ? layer.shared : layer.waving;
    }

    /** Copies a mixed range. SectionMaterialBuffer advances the byte position past any padding. */
    void writeIds(SectionGeometry.Layer range, ByteBuffer out) {
        Layer layer = this.layers.get(range.layer());
        out.asCharBuffer().put(layer.ids, range.firstQuad(), range.quadCount());
    }
}
