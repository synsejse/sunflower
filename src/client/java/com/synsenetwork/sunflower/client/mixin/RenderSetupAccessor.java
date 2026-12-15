package com.synsenetwork.sunflower.client.mixin;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    @Accessor("useLightmap")
    boolean sunflower$useLightmap();

    @Accessor("textureTransform")
    TextureTransform sunflower$textureTransform();
}
