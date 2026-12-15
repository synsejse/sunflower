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
    // --- Milestone #9 ---
    static final int FLAG_END_PORTAL = 1 << 16;
    static final int FLAG_WATER_MASK = 1 << 17;
    // Only for DynamicVertexConsumer, which turns them into effects of each vertex.
    static final int FLAG_IGNORES_OVERLAY = 1 << 18;
    static final int GLINT_SHIFT = 20;
    static final int GLINT_MASK = 3;

    /** One of {@code GLINT_*} in {@code entity_effects.slang}, 0 without the enchantment glint. */
    int glint() {
        return this.flags >> GLINT_SHIFT & GLINT_MASK;
    }
    // --- End of Milestone #9 ---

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
