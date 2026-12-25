package com.synsenetwork.sunflower.client.mixin.client.particle;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.particle.SuspendedParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Makes what drifts in water grey. Vanilla has it blue, to look as if it was under water. Our water colors the light on
 * it already, and with both it would be the only thing there that is a pure blue.
 */
@Mixin(SuspendedParticle.UnderwaterProvider.class)
public abstract class UnderwaterParticleMixin {
    /** About as bright as vanilla's color. */
    @Unique
    private static final float SUNFLOWER$GREY = 0.45F;

    @WrapOperation(method = "createParticle(Lnet/minecraft/core/particles/SimpleParticleType;"
            + "Lnet/minecraft/client/multiplayer/ClientLevel;DDDDDDLnet/minecraft/util/RandomSource;)"
            + "Lnet/minecraft/client/particle/Particle;", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/SuspendedParticle;setColor(FFF)V"))
    private void sunflower$leaveColorToWater(SuspendedParticle particle, float red, float green, float blue,
                                             Operation<Void> setColor) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.isActive()) {
            setColor.call(particle, SUNFLOWER$GREY, SUNFLOWER$GREY, SUNFLOWER$GREY);
        } else {
            setColor.call(particle, red, green, blue);
        }
    }
}
