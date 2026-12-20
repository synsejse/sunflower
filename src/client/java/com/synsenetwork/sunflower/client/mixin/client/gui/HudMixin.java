package com.synsenetwork.sunflower.client.mixin.client.gui;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Hud.class)
public abstract class HudMixin {
    /**
     * With an HDR display, the picture of the world replaces every pixel of vanilla's main target that nothing was
     * drawn on. A vignette there would leave none, so {@code HdrOutput} lays it over the picture instead.
     */
    @WrapWithCondition(method = "extractVignette", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V"))
    private boolean sunflower$deferVignette(GuiGraphicsExtractor graphics, RenderPipeline pipeline, Identifier texture,
                                            int x, int y, float u, float v, int width, int height,
                                            int textureWidth, int textureHeight, int tint) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isActive() || !renderer.hdr().drawsVignette()) {
            return true;
        }

        renderer.hdr().vignette(texture, tint);
        return false;
    }
}
