package com.synsenetwork.sunflower.gametest.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.synsenetwork.sunflower.gametest.TestSky;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Lets {@link TestSky} draw where mods with a sky of their own do, BetterEnd among them. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "executeSolid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup("
                    + "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;"
                    + "Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;"
                    + "Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
    private void sunflowerGametest$drawSky(CallbackInfo ci, @Local(argsOnly = true) RenderPass renderPass) {
        TestSky.draw(renderPass);
    }
}
