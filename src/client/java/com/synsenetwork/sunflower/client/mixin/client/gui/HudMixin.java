package com.synsenetwork.sunflower.client.mixin.client.gui;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Sunflower grades the corners itself. Only the world border needs vanilla's vignette. */
@Mixin(Hud.class)
public abstract class HudMixin {
    /** Leave the warning to fade in from zero, without changing the brightness vanilla tracks between frames. */
    @ModifyExpressionValue(method = "extractVignette", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/gui/Hud;vignetteBrightness:F"))
    private float sunflower$removeEdgeDarkening(float brightness) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.isActive() ? 0 : brightness;
    }

    /** A warning drawn on the backdrop would keep the HDR picture from replacing the darkened pixels. */
    @WrapWithCondition(method = "extractVignette", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit("
                    + "Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;"
                    + "Lnet/minecraft/resources/Identifier;IIFFIIIII)V"))
    private boolean sunflower$drawBorderWarning(GuiGraphicsExtractor graphics, RenderPipeline pipeline,
                                                 Identifier texture, int x, int y, float u, float v,
                                                 int width, int height, int textureWidth, int textureHeight, int tint) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isActive()) {
            return true;
        }

        // Vanilla makes the warning red by taking green and blue away. Outside its range there's nothing to draw.
        if (ARGB.green(tint) == 0) {
            return false;
        }
        if (!renderer.output.hdr.drawsVignette()) {
            return true;
        }

        renderer.output.hdr.vignette(texture, tint);
        return false;
    }
}
