package com.synsenetwork.sunflower.client.mixin.world.level.storage;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps vanilla from deleting or copying a save that distant terrain still writes to, a moment after the player has
 * left it.
 */
@Mixin(LevelStorageSource.class)
public abstract class LevelStorageSourceMixin {
    @Inject(method = {"createAccess", "validateAndCreateAccess"}, at = @At("HEAD"))
    private void sunflower$finishStoring(CallbackInfoReturnable<LevelStorageSource.LevelStorageAccess> cir) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.distantTerrain().finishClosing();
        }
    }
}
