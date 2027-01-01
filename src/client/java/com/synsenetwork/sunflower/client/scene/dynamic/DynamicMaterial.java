package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.synsenetwork.sunflower.client.data.EntityEffects.Glint;
import com.synsenetwork.sunflower.client.data.GeometryFlags;
import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/**
 * How one of vanilla's render types is assembled into triangles and traced.
 *
 * @param flags          see {@link GeometryFlags}
 * @param defaultColor   ARGB for vertices that come without a colour
 * @param defaultNormal  snorm8x4 for vertices that come without a normal, 0 to use the triangle's
 * @param surface        what {@code MaterialClassifier} makes of the texture, {@link SurfaceMaterial#UNKNOWN} if it
 *                       depends on the object
 * @param glint          the enchantment glint that it has
 * @param ignoresOverlay whether it neither turns red when hurt nor flashes white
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
        SurfaceMaterial surface,
        Glint glint,
        boolean ignoresOverlay) {

    /** Glowing surfaces let the sun through: fire or a beacon beam has nothing to block it with. */
    boolean castsShadow() {
        return this.layer != ChunkSectionLayer.TRANSLUCENT && this.surface != SurfaceMaterial.FIRE
                && (this.flags & GeometryFlags.UNLIT) == 0;
    }

    DynamicMaterial withTexture(int newTextureIndex) {
        return new DynamicMaterial(newTextureIndex, this.layer, this.flags, this.topology, this.defaultColor,
                this.defaultNormal, this.uOffset, this.vOffset, this.surface, this.glint, this.ignoresOverlay);
    }

    DynamicMaterial withLayer(ChunkSectionLayer newLayer) {
        return new DynamicMaterial(this.textureIndex, newLayer, this.flags, this.topology, this.defaultColor,
                this.defaultNormal, this.uOffset, this.vOffset, this.surface, this.glint, this.ignoresOverlay);
    }

    DynamicMaterial withSurface(SurfaceMaterial newSurface) {
        return new DynamicMaterial(this.textureIndex, this.layer, this.flags, this.topology, this.defaultColor,
                this.defaultNormal, this.uOffset, this.vOffset, newSurface, this.glint, this.ignoresOverlay);
    }
}
