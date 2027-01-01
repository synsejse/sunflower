package com.synsenetwork.sunflower.client.mixin.world.level.storage;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.file.Path;

/**
 * Keeps vanilla from deleting or copying a save that distant terrain still writes to, a moment after the player has
 * left it.
 */
@Mixin(LevelStorageSource.class)
public abstract class LevelStorageSourceMixin {
    @Shadow
    public abstract Path getLevelPath(String levelId);

    @Inject(method = {"createAccess", "validateAndCreateAccess"}, at = @At("HEAD"))
    private void sunflower$finishStoring(String levelId,
            CallbackInfoReturnable<LevelStorageSource.LevelStorageAccess> cir) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.scene.distantTerrain.finishClosing(this.getLevelPath(levelId));
        }
    }
}
