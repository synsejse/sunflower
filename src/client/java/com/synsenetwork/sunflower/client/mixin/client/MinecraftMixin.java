package com.synsenetwork.sunflower.client.mixin.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hands the screenshot key to the photo mode, lets everything stand still while that is open, and lets go of a world as
 * soon as the player leaves it.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @WrapWithCondition(method = "handleGlobalKeyPress", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Screenshot;grab(Lnet/minecraft/client/Minecraft;Z)V"))
    private boolean sunflower$openPhotoMode(Minecraft minecraft, boolean controlDown) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null || !renderer.isActive()
                || !renderer.photoMode().takeScreenshotKey(minecraft, controlDown);
    }

    /** Vanilla goes on with animated textures while the game is paused, and a long exposure would blur them. */
    @WrapWithCondition(method = "runTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/TextureManager;tick()V"))
    private boolean sunflower$freezeTextures(TextureManager textures) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null || !renderer.photoMode().isWorldFrozen((Minecraft) (Object) this);
    }

    /**
     * Vanilla keeps terrain buffers alive until the next world, and drops tasks that would release them later. Distant
     * terrain has to stop reading before the server stops.
     */
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"))
    private void sunflower$releaseScene(Screen screen, boolean keepResourcePacks, boolean stopSound, CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.releaseScene();
        }
    }
}
