package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.synsenetwork.sunflower.client.mixin.renderpearl.frontend.FrontendRenderPassAccessor;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.environment.ModSky;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fabric fires its terrain events around the calls to renderGroup. Keep the calls, but leave the atlas,
 * lightmap and layer pipelines alone when LevelRendererMixin has suppressed all section draws. What mods draw from
 * here on belongs on top of the terrain and shows again, but not in the image of {@link ModSky}.
 */
@Mixin(ChunkSectionsToRender.class)
public abstract class ChunkSectionsToRenderMixin {
    @Inject(method = "renderGroup", at = @At("HEAD"), cancellable = true)
    private void sunflower$skipTerrainBindings(CallbackInfo ci, @Local(argsOnly = true) RenderPass renderPass,
                                               @Local(argsOnly = true) ChunkSectionLayerGroup group) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isActive()) {
            return;
        }

        ci.cancel();
        FrontendRenderPassAccessor pass = (FrontendRenderPassAccessor) renderPass;
        if (renderer.environment.modSky.isDrawing()) {
            pass.sunflower$backend().enableScissor(0, 0, 0, 0);
            return;
        }
        if (group == ChunkSectionLayerGroup.OPAQUE) {
            renderer.environment.modSky.endHidden(pass.sunflower$boundPipeline() != null);
        }
        renderPass.disableScissor();
    }
}
