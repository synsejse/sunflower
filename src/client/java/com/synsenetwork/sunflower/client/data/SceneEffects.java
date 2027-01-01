package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * {@code SceneEffects} in {@code scene_effects.slang}: portals, the enchantment glint, and the lights of entities.
 *
 * @param glintStrength       0 without glint textures
 * @param itemGlintTexture    in the {@code TextureTable}
 * @param netherPortal        its sprite in the block atlas
 * @param cameraBlockFraction where in its block the camera is
 * @param glintOffsetU        how far the glint has moved over the texture
 * @param lights              one for each of the {@link #LIGHT_SLOTS}, {@code null} where there is none
 */
public record SceneEffects(float glintStrength, int itemGlintTexture, int armorGlintTexture, Sprite netherPortal,
                           Vec3 cameraBlockFraction, float glintOffsetU, float glintOffsetV,
                           @Nullable EntityLight[] lights) implements ShaderStruct {
    /** {@code ENTITY_LIGHT_SLOTS} in {@code scene_effects.slang}. */
    public static final int LIGHT_SLOTS = 31;
    public static final int SIZE_BYTES = 64 + LIGHT_SLOTS * EntityLight.SIZE_BYTES;

    /** The corner of a part of a texture and its size, in UV. */
    public record Sprite(float u, float v, float width, float height) {
    }

    @Override
    public void write(Std140Writer out) {
        int lightCount = LIGHT_SLOTS;
        while (lightCount > 0 && this.lights[lightCount - 1] == null) {
            lightCount--;
        }

        out.put(lightCount)
                .put(this.glintStrength)
                .put(this.itemGlintTexture)
                .put(this.armorGlintTexture)
                .put(this.netherPortal.u)
                .put(this.netherPortal.v)
                .put(this.netherPortal.width)
                .put(this.netherPortal.height)
                .put(this.cameraBlockFraction)
                .put(this.glintOffsetU, this.glintOffsetV)
                .alignToStruct();
        for (EntityLight light : this.lights) {
            (light != null ? light : EntityLight.NONE).write(out);
        }
    }
}
