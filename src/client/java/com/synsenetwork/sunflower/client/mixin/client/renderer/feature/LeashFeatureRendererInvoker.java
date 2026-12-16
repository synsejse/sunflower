package com.synsenetwork.sunflower.client.mixin.client.renderer.feature;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.LeashFeatureRenderer;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LeashFeatureRenderer.class)
public interface LeashFeatureRendererInvoker {
    @Invoker("addVertexPair")
    static void sunflower$addVertexPair(VertexConsumer builder, Matrix4fc pose, float dx, float dy, float dz,
                                        float fudge, float dxOff, float dzOff, int k, boolean backwards,
                                        EntityRenderState.LeashState state) {
        throw new AssertionError();
    }
}
