package com.synsenetwork.sunflower.client.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.Camera;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Camera.class)
public abstract class CameraMixin {
    /** The frame warp traces more than the display shows, and entities must not be missing there. */
    @ModifyReturnValue(method = "createProjectionMatrixForCulling", at = @At("RETURN"))
    private Matrix4f sunflower$widenForFrameWarp(Matrix4f projection) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.isEnabled()) {
            renderer.frameWarp().widenForCulling(projection);
        }
        return projection;
    }
}
