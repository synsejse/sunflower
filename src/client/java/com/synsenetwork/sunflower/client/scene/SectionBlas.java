package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A section's quads of one kind, one geometry per layer. Vertices are relative to the origin.
 *
 * @param materials {@code null} if the section was meshed without them
 */
record SectionBlas(
        AccelerationStructure structure,
        BlockPos origin,
        List<SectionGeometry.Layer> layers,
        Kind kind,
        @Nullable MaterialBuffer materials,
        long uncompactedSizeBytes,
        boolean compacted) {

    enum Kind {
        /** All that is opaque and never moves. */
        STILL,
        /**
         * What moves in the wind, at rest as vanilla uploaded it, see {@link WavingFoliage}. Apart from the others,
         * which can then stay as they are.
         */
        WAVING,
        TRANSLUCENT
    }

    SectionBlas(AccelerationStructure structure, BlockPos origin, List<SectionGeometry.Layer> layers,
                Kind kind, @Nullable MaterialBuffer materials) {
        this(structure, origin, layers, kind, materials, structure.sizeBytes, false);
    }

    SectionBlas withCompacted(AccelerationStructure compactedStructure) {
        return new SectionBlas(compactedStructure, this.origin, this.layers, this.kind, this.materials,
                this.uncompactedSizeBytes, true);
    }

    /** Frees everything it has on the GPU. Compaction only replaces the structure. */
    void close() {
        this.structure.close();
        if (this.materials != null) {
            this.materials.close();
        }
    }

    long materialAddress(int layer) {
        return this.materials != null ? this.materials.layerAddress(layer) : 0;
    }

    int triangleCount() {
        int total = 0;
        for (SectionGeometry.Layer layer : this.layers) {
            total += layer.triangleCount();
        }
        return total;
    }
}
