package com.synsenetwork.sunflower.client.mixin.client.particle;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.ParticleMotion;
import com.synsenetwork.sunflower.client.scene.section.LightWord;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Keeps a particle's identity and its own light when vanilla turns it into anonymous quads. */
@Mixin(SingleQuadParticle.class)
public abstract class SingleQuadParticleMixin extends Particle {
    @Unique
    private static final String EXTRACT = "extractRotatedQuad(Lnet/minecraft/client/renderer/state/level/"
            + "QuadParticleRenderState;Lorg/joml/Quaternionf;FFFF)V";
    /** One less than what tells entity_effects.slang that vanilla lights something fully. */
    @Unique
    private static final int MAX_LIGHT_AROUND = 239;
    /** What TerrainParticle multiplies the color of its block with, to look as shaded as the block's sides. */
    @Unique
    private static final float SHADE_OF_CRUMBS = 0.6F;

    @Unique
    private @Nullable ParticleMotion sunflower$motion;

    private SingleQuadParticleMixin(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    @ModifyExpressionValue(method = EXTRACT, at = @At(value = "INVOKE",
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

    /** The crumbs of blocks get their shade from the traced light. With vanilla's on top they were nearly black. */
    @ModifyExpressionValue(method = EXTRACT, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/ARGB;colorFromFloat(FFFF)I"))
    private int sunflower$takeShadeOffCrumbs(int color) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isActive() || !((Object) this instanceof TerrainParticle)) {
            return color;
        }
        return ARGB.scaleRGB(color, 1 / SHADE_OF_CRUMBS);
    }

    /** Vanilla adds what glowing particles give off to the light around them. The shaders need to know both. */
    @ModifyExpressionValue(method = EXTRACT, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/SingleQuadParticle;getLightCoords(F)I"))
    private int sunflower$splitLight(int light, @Local(argsOnly = true, ordinal = 3) float partialTick) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        int block = LightCoordsUtil.smoothBlock(light);
        if (block == 0 || renderer == null || !renderer.isActive()) {
            return light;
        }

        int around = Math.min(LightCoordsUtil.smoothBlock(super.getLightCoords(partialTick)), block);
        return LightCoordsUtil.smoothPack(Math.min(around, MAX_LIGHT_AROUND), LightCoordsUtil.smoothSky(light))
                | block - around << LightWord.OWN_LIGHT_SHIFT;
    }
}
