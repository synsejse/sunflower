package com.synsenetwork.sunflower.client.mixin.client.particle;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicMaterials;
import net.minecraft.client.particle.DripParticle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** The same as {@link WaterDropParticleMixin} for water that drips from leaves and ceilings. */
@Mixin(DripParticle.class)
public abstract class DripParticleMixin {
    @Shadow
    @Final
    private Fluid type;

    @ModifyReturnValue(method = "getLayer", at = @At("RETURN"))
    private SingleQuadParticle.Layer sunflower$lookLikeRain(SingleQuadParticle.Layer layer) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return this.type == Fluids.WATER && renderer != null && renderer.isActive()
                ? DynamicMaterials.WATER_DROPS : layer;
    }
}
