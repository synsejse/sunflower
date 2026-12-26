package com.synsenetwork.sunflower.client.mixin.client.renderer.texture;

import com.synsenetwork.sunflower.client.scene.material.SpriteSummary;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Looks at the image while it is loaded, as mesh workers must not do so while a reload may close it. */
@Mixin(SpriteContents.class)
public abstract class SpriteContentsMixin implements SpriteSummary.Holder {
    @Unique
    private SpriteSummary sunflower$summary;

    @Inject(method = "<init>(Lnet/minecraft/resources/Identifier;"
            + "Lnet/minecraft/client/resources/metadata/animation/FrameSize;"
            + "Lcom/mojang/blaze3d/platform/NativeImage;Ljava/util/Optional;Ljava/util/List;Ljava/util/Optional;)V",
            at = @At("RETURN"))
    private void sunflower$measure(CallbackInfo ci) {
        this.sunflower$summary = SpriteSummary.of((SpriteContents) (Object) this);
    }

    @Override
    public SpriteSummary sunflower$summary() {
        return this.sunflower$summary;
    }
}
