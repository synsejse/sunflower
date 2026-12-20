package com.synsenetwork.sunflower.client.mixin.client.renderer.feature;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Vanilla prepares a particle transform even when all particle quads went to the traced scene. */
@Mixin(QuadParticleFeatureRenderer.class)
public abstract class QuadParticleFeatureRendererMixin {
    @Shadow
    @Final
    private List<?> groups;

    @Inject(method = "finishPrepare", at = @At("HEAD"), cancellable = true)
    private void sunflower$skipUnusedTransform(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.isActive() && this.groups.isEmpty()) {
            ci.cancel();
        }
    }
}
