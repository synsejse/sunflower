package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.GreedyMesher;
import com.synsenetwork.sunflower.client.scene.section.SectionMaterialRecorder;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Takes a {@link SectionMaterialRecorder} along while vanilla meshes a section, which there is none of while ray
 * tracing is off. Only watches the calls that add quads, as Fabric's renderer API redirects them.
 */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
    @Unique
    private static final String SUNFLOWER$TESSELATE_FLUID =
            "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate("
                    + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/client/renderer/block/FluidRenderer$Output;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/material/FluidState;)V";
    @Unique
    private static final String SUNFLOWER$TESSELATE_BLOCK =
            "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock("
                    + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                    + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";

    /** Vertex colours must hold nothing but the tint. */
    @ModifyVariable(method = "<init>", at = @At("CTOR_HEAD"), argsOnly = true, ordinal = 0)
    private boolean sunflower$noAmbientOcclusion(boolean ambientOcclusion) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return ambientOcclusion && (renderer == null || !renderer.isEnabled());
    }

    @Inject(method = "compile", at = @At("HEAD"))
    private void sunflower$begin(SectionPos section, RenderSectionRegion region, VertexSorting sorting,
                                 SectionBufferBuilderPack builders,
                                 CallbackInfoReturnable<SectionCompiler.Results> cir,
                                 @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return;
        }

        GreedyMesher greedy = ((GreedyMesher.Holder) (Object) builders).sunflower$greedyMesher();
        recorder.set(new SectionMaterialRecorder(region, section, renderer.scene.materials,
                renderer.scene.foliageClassifier, greedy));
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$TESSELATE_FLUID, shift = At.Shift.AFTER))
    private void sunflower$endFluid(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                    @Local(name = "pos") BlockPos pos, @Local BlockState state,
                                    @Local FluidState fluid,
                                    @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                    @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().record(pos, state, fluid, layers);
        }
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$TESSELATE_BLOCK, shift = At.Shift.AFTER))
    private void sunflower$endModel(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                    @Local(name = "pos") BlockPos pos, @Local BlockState state,
                                    @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                    @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().record(pos, state, null, layers);
        }
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void sunflower$finish(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                  @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().finish(cir.getReturnValue());
        }
    }
}
