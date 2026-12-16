package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.class)
public abstract class SectionRenderDispatcherMixin {
    @Inject(method = "dispose", at = @At("HEAD"))
    private void sunflower$releaseScene(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        renderer.releaseScene();
    }
}
