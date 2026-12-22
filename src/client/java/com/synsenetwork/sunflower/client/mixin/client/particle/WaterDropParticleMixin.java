package com.synsenetwork.sunflower.client.mixin.client.particle;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicMaterials;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.WaterDropParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Splashes of rain and of whatever falls into water look like our rain, not as blue as vanilla's. */
@Mixin(WaterDropParticle.class)
public abstract class WaterDropParticleMixin {
    @ModifyReturnValue(method = "getLayer", at = @At("RETURN"))
    private SingleQuadParticle.Layer sunflower$lookLikeRain(SingleQuadParticle.Layer layer) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.isActive() ? DynamicMaterials.WATER_DROPS : layer;
    }
}
