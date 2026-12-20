package com.synsenetwork.sunflower.client.mixin.client.particle;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.ParticleMotion;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Keeps a particle's identity when vanilla turns it into anonymous quads. */
@Mixin(SingleQuadParticle.class)
public abstract class SingleQuadParticleMixin {
    @Unique
    private @Nullable ParticleMotion sunflower$motion;

    @ModifyExpressionValue(method = "extractRotatedQuad(Lnet/minecraft/client/renderer/state/level/"
            + "QuadParticleRenderState;Lorg/joml/Quaternionf;FFFF)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/SingleQuadParticle;getLayer()"
                    + "Lnet/minecraft/client/particle/SingleQuadParticle$Layer;"))
    private SingleQuadParticle.Layer sunflower$trackQuad(SingleQuadParticle.Layer layer,
            @Local(argsOnly = true) QuadParticleRenderState state) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.isActive()) {
            if (this.sunflower$motion == null) {
                this.sunflower$motion = new ParticleMotion();
            }
            ((ParticleMotion.Holder) state).sunflower$particleBatch().add(layer, this.sunflower$motion);
        }
        return layer;
    }
}
