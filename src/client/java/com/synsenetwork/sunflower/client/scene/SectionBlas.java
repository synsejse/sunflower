package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.client.vk.AccelerationStructure;
import net.minecraft.core.BlockPos;

import java.util.List;

/** A section's opaque or translucent quads, one geometry per layer. Vertices are relative to the origin. */
record SectionBlas(
        AccelerationStructure structure,
        BlockPos origin,
        List<SectionGeometry.Layer> layers,
        boolean translucent,
        long uncompactedSizeBytes,
        boolean compacted) {

    SectionBlas(AccelerationStructure structure, BlockPos origin, List<SectionGeometry.Layer> layers,
                boolean translucent) {
        this(structure, origin, layers, translucent, structure.sizeBytes, false);
    }

    SectionBlas withCompacted(AccelerationStructure compactedStructure) {
        return new SectionBlas(compactedStructure, this.origin, this.layers, this.translucent,
                this.uncompactedSizeBytes, true);
    }

    int triangleCount() {
        int total = 0;
        for (SectionGeometry.Layer layer : this.layers) {
            total += layer.triangleCount();
        }
        return total;
    }
}
