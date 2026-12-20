package com.synsenetwork.sunflower.client.mixin.client.renderer.state.level;

import com.synsenetwork.sunflower.client.scene.dynamic.ParticleMotion;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Carries the particle behind each quad from extraction to submission, for the lifetime of the quads. */
@Mixin(QuadParticleRenderState.class)
public abstract class QuadParticleRenderStateMixin implements ParticleMotion.Holder {
    @Unique
    private final ParticleMotion.Batch sunflower$particles = new ParticleMotion.Batch();

    @Override
    public ParticleMotion.Batch sunflower$particleBatch() {
        return this.sunflower$particles;
    }

    @Inject(method = "clear", at = @At("TAIL"))
    private void sunflower$clearParticles(CallbackInfo ci) {
        this.sunflower$particles.clear();
    }
}
