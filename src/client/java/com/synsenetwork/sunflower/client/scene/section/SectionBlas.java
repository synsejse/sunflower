package com.synsenetwork.sunflower.client.scene.section;

import com.synsenetwork.sunflower.client.scene.material.SurfaceMaterial;
import com.synsenetwork.sunflower.client.vulkan.acceleration.AccelerationStructure;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A section's quads of one kind, one geometry per layer. Vertices are relative to the origin.
 *
 * @param triangleCount of the BLAS, which greedy meshing leaves fewer than the layers have
 * @param materials {@code null} if the section was meshed without them
 */
public record SectionBlas(
        AccelerationStructure structure,
        BlockPos origin,
        List<SectionGeometry.Layer> layers,
        Kind kind,
        @Nullable SectionMaterialBuffer materials,
        int triangleCount,
        long uncompactedSizeBytes,
        boolean compacted) {

    public enum Kind {
        /** All that is opaque and never moves. */
        STILL,
        /**
         * What moves in the wind, at rest as vanilla uploaded it, see {@code WavingFoliage}. Apart from the others,
         * which can then stay as they are.
         */
        WAVING,
        TRANSLUCENT
    }

    SectionBlas(AccelerationStructure structure, BlockPos origin, List<SectionGeometry.Layer> layers,
                Kind kind, @Nullable SectionMaterialBuffer materials, int triangleCount) {
        this(structure, origin, layers, kind, materials, triangleCount, structure.sizeBytes, false);
    }

    SectionBlas withCompacted(AccelerationStructure compactedStructure) {
        return new SectionBlas(compactedStructure, this.origin, this.layers, this.kind, this.materials,
                this.triangleCount, this.uncompactedSizeBytes, true);
    }

    /** Frees everything it has on the GPU. Compaction only replaces the structure. */
    void close() {
        this.structure.close();
        if (this.materials != null) {
            this.materials.close();
        }
    }

    /** Used by loadMaterial when this layer has no per-quad IDs. */
    public SurfaceMaterial material(int layer) {
        return this.materials != null ? this.materials.material(layer) : SurfaceMaterial.UNKNOWN;
    }

    public long materialAddress(int layer) {
        return this.materials != null ? this.materials.layerAddress(layer) : 0;
    }

    /** For {@code originalFace} in {@code ray_traversal.slang}, 0 for a layer whose quads keep their own triangles. */
    public long faceMapAddress(int layer) {
        return this.materials != null && GreedyMesh.LAYERS.contains(this.layers.get(layer).layer())
                ? this.materials.faceMapAddress : 0;
    }
}
