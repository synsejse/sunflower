package com.synsenetwork.sunflower.client.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.TranslucentMaterials;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Marks water and glass in the finished mesh, whichever renderer has put their quads there. */
@Mixin(SectionCompiler.class)
public abstract class SectionMaterialsMixin {
    @Inject(method = "compile", at = @At("RETURN"))
    private void sunflower$markMaterials(SectionPos section, RenderSectionRegion region, VertexSorting sorting,
                                         SectionBufferBuilderPack builders,
                                         CallbackInfoReturnable<SectionCompiler.Results> cir) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        MeshData translucent = cir.getReturnValue().renderedLayers.get(ChunkSectionLayer.TRANSLUCENT);
        if (translucent != null) {
            new TranslucentMaterials(region, section).mark(translucent);
        }
    }
}
