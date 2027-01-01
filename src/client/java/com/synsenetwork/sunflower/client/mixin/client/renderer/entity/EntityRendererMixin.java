package com.synsenetwork.sunflower.client.mixin.client.renderer.entity;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * What the traced world doesn't need of an entity. Other views still do. The priority is above the default for the last
 * word on an entity's light, after mods for dynamic lights.
 */
@Mixin(value = EntityRenderer.class, priority = 1100)
public abstract class EntityRendererMixin {
    @Unique
    private static final int BRIGHTEST_AROUND = 14;

    @Unique
    private static boolean sunflower$isExtracting() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.scene.dynamic.entities().isExtracting();
    }

    /**
     * Shaders take 15 for an entity that glows by itself, see {@code ownLightOf} in {@code entity_effects.slang}. That
     * is up to its renderer, which overrides this, or to fire. Light blocks around it and what it holds don't count.
     */
    @ModifyReturnValue(method = "getBlockLightLevel", at = @At("RETURN"))
    private int sunflower$keepLightAroundApart(int level, Entity entity, BlockPos pos) {
        return entity.isOnFire() || !sunflower$isExtracting() ? level : Math.min(level, BRIGHTEST_AROUND);
    }

    /** Shadows are traced. */
    @Inject(method = "extractShadow", at = @At("HEAD"), cancellable = true)
    private void sunflower$skipGroundShadow(EntityRenderState state, Minecraft minecraft, Level level,
                                               CallbackInfo ci) {
        if (sunflower$isExtracting()) {
            state.shadowPieces.clear();
            state.shadowRadius = 0;
            ci.cancel();
        }
    }
}
