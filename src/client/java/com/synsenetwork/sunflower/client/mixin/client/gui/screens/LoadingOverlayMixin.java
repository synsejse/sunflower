package com.synsenetwork.sunflower.client.mixin.client.gui.screens;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LoadingOverlay;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minecraft's loading screen also waits for Sunflower's shaders to compile. Vanilla's bar only counts its own loading,
 * which may be done while they still compile, so the bar and a line under it show how far they are.
 */
@Mixin(LoadingOverlay.class)
public abstract class LoadingOverlayMixin {
    @Shadow
    @Final
    private Minecraft minecraft;

    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ReloadInstance;getActualProgress()F"))
    private float sunflower$countShaders(float progress) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null ? progress : renderer.shaderPreparation().progress(progress);
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void sunflower$writeShaderProgress(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a,
                                               CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.shaderPreparation().extractLine(graphics, this.minecraft.font);
        }
    }
}
