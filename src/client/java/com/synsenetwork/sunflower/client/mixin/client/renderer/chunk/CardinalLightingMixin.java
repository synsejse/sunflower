package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.world.level.CardinalLighting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Vertex colours must hold nothing but the tint, so no baked shade per face direction. */
@Mixin({RenderSectionRegion.class, MovingBlockRenderState.class})
public abstract class CardinalLightingMixin {
    @Unique
    private static final CardinalLighting SUNFLOWER$UNSHADED = new CardinalLighting(1, 1, 1, 1, 1, 1);

    @ModifyReturnValue(method = "cardinalLighting", at = @At("RETURN"))
    private CardinalLighting sunflower$unshaded(CardinalLighting original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.isEnabled() ? SUNFLOWER$UNSHADED : original;
    }
}
