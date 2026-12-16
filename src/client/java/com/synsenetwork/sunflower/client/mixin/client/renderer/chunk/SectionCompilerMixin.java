package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.section.SectionMaterialRecorder;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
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
    private static final String SUNFLOWER$GET_BLOCK_STATE =
            "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState("
                    + "Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;";
    @Unique
    private static final String SUNFLOWER$GET_RENDER_SHAPE =
            "Lnet/minecraft/world/level/block/state/BlockState;getRenderShape()"
                    + "Lnet/minecraft/world/level/block/RenderShape;";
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

        recorder.set(new SectionMaterialRecorder(region, section, renderer.materials(), renderer.foliageClassifier()));
    }

    @ModifyExpressionValue(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$GET_BLOCK_STATE))
    private BlockState sunflower$beginBlock(BlockState state, @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                            @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().beginBlock(state, layers);
        }
        return state;
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$GET_RENDER_SHAPE))
    private void sunflower$endFluid(CallbackInfoReturnable<SectionCompiler.Results> cir, @Local BlockState state,
                                    @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                    @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().endFluid(state, layers);
        }
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$TESSELATE_BLOCK))
    private void sunflower$beginModel(CallbackInfoReturnable<SectionCompiler.Results> cir, @Local BlockState state,
                                      @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                      @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().beginModel(state, layers);
        }
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$TESSELATE_BLOCK, shift = At.Shift.AFTER))
    private void sunflower$endModel(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                    @Local(name = "pos") BlockPos pos,
                                    @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                    @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().endModel(pos, layers);
        }
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = "Ljava/util/Map;entrySet()Ljava/util/Set;"))
    private void sunflower$endBlocks(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                     @Local Map<ChunkSectionLayer, BufferBuilder> layers,
                                     @Share("recorder") LocalRef<SectionMaterialRecorder> recorder) {
        if (recorder.get() != null) {
            recorder.get().endBlocks(layers);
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
