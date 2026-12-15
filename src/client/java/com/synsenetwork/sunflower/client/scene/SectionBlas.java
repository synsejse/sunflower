package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A section's opaque or translucent quads, one geometry per layer. Vertices are relative to the origin.
 *
 * @param materials {@code null} if the section was meshed without them
 */
record SectionBlas(
        AccelerationStructure structure,
        BlockPos origin,
        List<SectionGeometry.Layer> layers,
        boolean translucent,
        @Nullable MaterialBuffer materials,
        long uncompactedSizeBytes,
        boolean compacted) {

    SectionBlas(AccelerationStructure structure, BlockPos origin, List<SectionGeometry.Layer> layers,
                boolean translucent, @Nullable MaterialBuffer materials) {
        this(structure, origin, layers, translucent, materials, structure.sizeBytes, false);
    }

    SectionBlas withCompacted(AccelerationStructure compactedStructure) {
        return new SectionBlas(compactedStructure, this.origin, this.layers, this.translucent,
                this.materials, this.uncompactedSizeBytes, true);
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
