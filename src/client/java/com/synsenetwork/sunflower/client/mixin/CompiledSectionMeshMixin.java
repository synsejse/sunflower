package com.synsenetwork.sunflower.client.mixin;

import com.synsenetwork.sunflower.client.scene.SectionMaterials;
import com.synsenetwork.sunflower.client.scene.WavingQuads;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Takes material IDs and waving quad counts over from the compiler results, which don't outlive the upload. */
@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin implements WavingQuads {
    @Unique
    private final int[] sunflower$wavingQuads = new int[ChunkSectionLayer.values().length];

    @Inject(method = "<init>", at = @At("TAIL"))
    private void sunflower$takeCompilerData(TranslucencyPointOfView pointOfView, SectionCompiler.Results results,
                                            long compileTaskStartTimeNs, CallbackInfo ci) {
        ((SectionMaterials.Holder) this).sunflower$setMaterials(
                ((SectionMaterials.Holder) (Object) results).sunflower$materials());
        for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
            this.sunflower$setWavingQuads(layer, ((WavingQuads) (Object) results).sunflower$wavingQuads(layer));
        }
    }

    @Override
    public int sunflower$wavingQuads(ChunkSectionLayer layer) {
        return this.sunflower$wavingQuads[layer.ordinal()];
    }

    @Override
    public void sunflower$setWavingQuads(ChunkSectionLayer layer, int count) {
        this.sunflower$wavingQuads[layer.ordinal()] = count;
    }
}
