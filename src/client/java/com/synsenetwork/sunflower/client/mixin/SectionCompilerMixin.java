package com.synsenetwork.sunflower.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.MaterialClassifier;
import com.synsenetwork.sunflower.client.scene.SectionMaterials;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Vertex colours must hold nothing but the tint, so no baked ambient occlusion. What they can't hold is which material
 * each quad has, which goes into the section's {@link SectionMaterials}.
 */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
    @ModifyVariable(method = "<init>", at = @At("CTOR_HEAD"), argsOnly = true, ordinal = 0)
    private boolean sunflower$noAmbientOcclusion(boolean ambientOcclusion) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return ambientOcclusion && (renderer == null || !renderer.isEnabled());
    }

    // --- Milestone #4 ---
    // Every quad belongs to whatever was meshed since the last look at the builders, be it by vanilla or by Fabric.

    @ModifyExpressionValue(method = "compile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState sunflower$nextBlock(BlockState state, @Local SectionCompiler.Results results,
                                           @Local Map<ChunkSectionLayer, BufferBuilder> builders,
                                           @Share("material") LocalIntRef material) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (state.isAir() || renderer == null || !renderer.isEnabled()) {
            return state;
        }

        var holder = (SectionMaterials.Holder) (Object) results;
        if (holder.sunflower$materials() == null) {
            holder.sunflower$setMaterials(new SectionMaterials());
        }
        holder.sunflower$materials().assign(builders, material.get());
        material.set(renderer.materials().block(state));
        return state;
    }

    /** Whether a block holds a fluid or not: its model always comes last. */
    @Inject(method = "compile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;getRenderShape()Lnet/minecraft/world/level/block/RenderShape;"))
    private void sunflower$fluidDone(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                     @Local SectionCompiler.Results results, @Local BlockState state,
                                     @Local Map<ChunkSectionLayer, BufferBuilder> builders) {
        SectionMaterials materials = ((SectionMaterials.Holder) (Object) results).sunflower$materials();
        if (materials == null || state.getFluidState().isEmpty()) {
            return;
        }

        MaterialClassifier classifier = SunflowerRenderer.instance().materials();
        materials.assign(builders, classifier.block(state.getFluidState().createLegacyBlock()));
    }

    @Inject(method = "compile", at = @At(value = "INVOKE", target = "Ljava/util/Map;entrySet()Ljava/util/Set;"))
    private void sunflower$lastBlockDone(CallbackInfoReturnable<SectionCompiler.Results> cir,
                                         @Local SectionCompiler.Results results,
                                         @Local Map<ChunkSectionLayer, BufferBuilder> builders,
                                         @Share("material") LocalIntRef material) {
        SectionMaterials materials = ((SectionMaterials.Holder) (Object) results).sunflower$materials();
        if (materials != null) {
            materials.assign(builders, material.get());
        }
    }
    // ---
}
