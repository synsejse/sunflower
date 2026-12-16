package com.synsenetwork.sunflower.client.mixin.client.renderer.feature;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.feature.FlameFeatureRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(FlameFeatureRenderer.class)
public interface FlameFeatureRendererInvoker {
    @Invoker("prepare")
    void sunflower$prepare(FlameFeatureRenderer.Submit submit, VertexConsumer buffer, TextureAtlasSprite fire1,
                           TextureAtlasSprite fire2);
}
