package com.synsenetwork.sunflower.client.mixin.client.renderer;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    /** The only place that has the projection with view bobbing, hurt tilt and nausea in it. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private void sunflower$captureProjection(CallbackInfo ci, @Local Matrix4f projection) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        renderer.setProjection(projection);
    }

    /** Its many passes would blend layers the traced image already has; without it vanilla needs a single one. */
    @ModifyReturnValue(method = "useImprovedTransparency", at = @At("RETURN"))
    private boolean sunflower$noOrderIndependentTransparency(boolean original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return original && (renderer == null || !renderer.isActive());
    }
}
