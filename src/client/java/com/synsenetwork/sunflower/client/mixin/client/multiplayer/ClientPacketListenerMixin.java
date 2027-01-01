package com.synsenetwork.sunflower.client.mixin.client.multiplayer;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lets explosions light up their surroundings. */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    /** Late enough to be on the render thread. */
    @Inject(method = "handleExplosion", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;trackExplosionEffects(Lnet/minecraft/world/phys/Vec3;FILnet/minecraft/util/random/WeightedList;)V"))
    private void sunflower$lightUp(ClientboundExplodePacket packet, CallbackInfo ci) {
        ParticleType<?> particle = packet.explosionParticle().getType();
        // Wind charges explode as well, but without fire.
        boolean isFiery = particle == ParticleTypes.EXPLOSION || particle == ParticleTypes.EXPLOSION_EMITTER;
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (isFiery && renderer != null && renderer.isEnabled()) {
            renderer.scene.entityLights.explode(packet.center(), packet.radius());
        }
    }
}
