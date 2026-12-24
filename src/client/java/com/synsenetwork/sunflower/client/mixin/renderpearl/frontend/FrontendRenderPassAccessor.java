package com.synsenetwork.sunflower.client.mixin.renderpearl.frontend;

import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FrontendRenderPass.class)
public interface FrontendRenderPassAccessor {
    @Accessor("backend")
    RenderPassBackend sunflower$backend();

    /** {@code null} until something is drawn. */
    @Accessor("boundPipeline")
    @Nullable FrontendRenderPipeline sunflower$boundPipeline();
}
