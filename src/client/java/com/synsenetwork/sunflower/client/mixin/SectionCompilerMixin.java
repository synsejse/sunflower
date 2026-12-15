package com.synsenetwork.sunflower.client.mixin;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Vertex colours must hold nothing but the tint, so no baked ambient occlusion. */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
    @ModifyVariable(method = "<init>", at = @At("CTOR_HEAD"), argsOnly = true, ordinal = 0)
    private boolean sunflower$noAmbientOcclusion(boolean ambientOcclusion) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return ambientOcclusion && (renderer == null || !renderer.isEnabled());
    }
}
