package com.synsenetwork.sunflower.client.mixin;

import com.synsenetwork.sunflower.client.scene.SectionMaterials;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void sunflower$keepMaterials(TranslucencyPointOfView pointOfView, SectionCompiler.Results results,
                                         long compileTaskStartTimeNs, CallbackInfo ci) {
        ((SectionMaterials.Holder) this).sunflower$setMaterials(
                ((SectionMaterials.Holder) (Object) results).sunflower$materials());
    }
}
