package com.synsenetwork.sunflower.client.mixin.client.renderer.chunk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep vanilla's mesh handles and upload lock while writing the terrain directly into GPU staging memory. */
@Mixin(SectionRenderDispatcher.class)
public abstract class SectionRenderDispatcherMixin {
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/StagingBuffer;create(Ljava/lang/String;"
                    + "Lcom/mojang/renderpearl/api/device/GpuDevice;I)Lcom/mojang/blaze3d/vertex/StagingBuffer;"))
    private StagingBuffer sunflower$stageTerrain(String name, GpuDevice device, int maximumBytes,
                                                 Operation<StagingBuffer> original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null || !renderer.isEnabled()) {
            return original.call(name, device, maximumBytes);
        }
        return renderer.scene.sections.createStaging(maximumBytes);
    }

    @Inject(method = "dispose", at = @At("HEAD"))
    private void sunflower$releaseScene(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        renderer.releaseScene();
    }
}
