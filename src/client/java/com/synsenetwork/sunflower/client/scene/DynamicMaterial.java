package com.synsenetwork.sunflower.client.scene;

import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/**
 * How one of vanilla's render types is assembled into triangles and traced.
 *
 * @param flags         {@code FLAG_*}, mirrored in {@code terrain.slang}
 * @param defaultColor  ARGB for vertices that come without a colour
 * @param defaultNormal snorm8x4 for vertices that come without a normal, 0 to use the triangle's
 * @param surface       what {@link MaterialClassifier} makes of the texture, {@code UNKNOWN} if it depends on the object
 */
record DynamicMaterial(
        int textureIndex,
        ChunkSectionLayer layer,
        int flags,
        PrimitiveTopology topology,
        int defaultColor,
        int defaultNormal,
        float uOffset,
        float vOffset,
        int surface) {

    // GeometryRecord.flags, mirrored in terrain.slang.
    static final int FLAG_DYNAMIC = 1;
    static final int FLAG_TWO_SIDED = 2;
    static final int FLAG_UNLIT = 4;
    static final int FLAG_ADDITIVE = 8;

    /** Glowing surfaces let the sun through: fire or a beacon beam has nothing to block it with. */
    boolean castsShadow() {
        return this.layer != ChunkSectionLayer.TRANSLUCENT && (this.flags & FLAG_UNLIT) == 0;
    }

    DynamicMaterial withLayer(ChunkSectionLayer newLayer) {
        return new DynamicMaterial(this.textureIndex, newLayer, this.flags, this.topology, this.defaultColor,
                this.defaultNormal, this.uOffset, this.vOffset, this.surface);
    }

    DynamicMaterial unlit() {
        return new DynamicMaterial(this.textureIndex, this.layer, this.flags | FLAG_UNLIT, this.topology,
                this.defaultColor, this.defaultNormal, this.uOffset, this.vOffset, this.surface);
    }
}
