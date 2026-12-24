package com.synsenetwork.sunflower.client.mixin.client.renderer;

import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SkyRenderer.class)
public interface SkyRendererInvoker {
    @Invoker("renderEndSky")
    void sunflower$renderEndSky(RenderPass renderPass);
}
