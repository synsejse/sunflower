package com.synsenetwork.sunflower.client.mixin.client.renderer.entity;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The world collector traces shadows and discards the projected pieces. Other views still need them. */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
    @Inject(method = "extractShadow", at = @At("HEAD"), cancellable = true)
    private void sunflower$skipGroundShadow(EntityRenderState state, Minecraft minecraft, Level level,
                                               CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.dynamic().entities().isExtracting()) {
            state.shadowPieces.clear();
            state.shadowRadius = 0;
            ci.cancel();
        }
    }
}
