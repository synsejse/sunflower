package com.synsenetwork.sunflower.client.mixin.client.renderer.blockentity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicCaptureCollector;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hands over the patterns of a traced banner or shield together, instead of one by one. */
@Mixin(BannerRenderer.class)
abstract class BannerRendererMixin {
    @Inject(method = "submitPatterns", at = @At("HEAD"), cancellable = true)
    private static <S> void sunflower$submitPatterns(
            SpriteGetter sprites, PoseStack poseStack, SubmitNodeCollector collector, int lightCoords,
            int overlayCoords, Model<S> model, S state, boolean isBanner, DyeColor baseColor,
            BannerPatternLayers patterns, CallbackInfo ci) {
        if (collector instanceof DynamicCaptureCollector capture) {
            capture.submitPatterns(sprites, poseStack, lightCoords, overlayCoords, model, state, isBanner, baseColor,
                    patterns);
            ci.cancel();
        }
    }
}
