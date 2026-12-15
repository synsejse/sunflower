package com.synsenetwork.sunflower.client.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.FoliageMesher;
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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Lets {@link FoliageMesher} follow which block adds which vertices. Only watches the call that adds them, as Fabric's
 * renderer API redirects it.
 */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerFoliageMixin {
    @Unique
    private static final String SUNFLOWER$TESSELATE_BLOCK =
            "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock("
                    + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                    + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";

    @Inject(method = "compile", at = @At("HEAD"))
    private void sunflower$beginFoliage(SectionPos sectionPos, RenderSectionRegion region, VertexSorting sorting,
                                        SectionBufferBuilderPack builders,
                                        CallbackInfoReturnable<SectionCompiler.Results> cir,
                                        @Share("foliage") LocalRef<FoliageMesher> foliage) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.isEnabled()) {
            foliage.set(new FoliageMesher(renderer.foliageClassifier(), region, sectionPos));
        }
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$TESSELATE_BLOCK))
    private void sunflower$beginBlock(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                      @Local(name = "blockState") BlockState state,
                                      @Local(name = "startedLayers") Map<ChunkSectionLayer, BufferBuilder> layers,
                                      @Share("foliage") LocalRef<FoliageMesher> foliage) {
        if (foliage.get() != null) {
            foliage.get().beginBlock(state, layers);
        }
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = SUNFLOWER$TESSELATE_BLOCK, shift = At.Shift.AFTER))
    private void sunflower$endBlock(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                    @Local(name = "pos") BlockPos pos,
                                    @Local(name = "startedLayers") Map<ChunkSectionLayer, BufferBuilder> layers,
                                    @Share("foliage") LocalRef<FoliageMesher> foliage) {
        if (foliage.get() != null) {
            foliage.get().endBlock(pos, layers);
        }
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void sunflower$finishFoliage(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                         @Share("foliage") LocalRef<FoliageMesher> foliage) {
        if (foliage.get() != null) {
            foliage.get().finish(cir.getReturnValue());
        }
    }
}
