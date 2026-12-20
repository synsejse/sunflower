package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.synsenetwork.sunflower.client.scene.section.SectionMaterials;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Takes the materials over from the compiler results, which don't outlive the upload. */
@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void sunflower$transferMaterials(TranslucencyPointOfView pointOfView, SectionCompiler.Results results,
                                         long compileTaskStartTimeNs, CallbackInfo ci) {
        ((SectionMaterials.Holder) this).sunflower$setMaterials(
                ((SectionMaterials.Holder) (Object) results).sunflower$takeMaterials());
    }
}
