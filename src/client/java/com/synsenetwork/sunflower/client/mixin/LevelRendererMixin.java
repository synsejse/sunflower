package com.synsenetwork.sunflower.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps vanilla from drawing the world. What remains of its main pass goes on top of the traced image: block outline,
 * block breaking, gizmos and the world border. Order-independent transparency is off, see {@link GameRendererMixin}.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Unique
    private boolean sunflower$isTracing() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.isActive();
    }

    @Inject(method = "extractSectionDrawGroups", at = @At("HEAD"), cancellable = true)
    private void sunflower$noTerrain(CallbackInfoReturnable<Integer> cir) {
        if (this.sunflower$isTracing()) {
            cir.setReturnValue(0);
        }
    }

    /** Late enough for vanilla to create its sky renderer, which also computes the sun's position. */
    @Inject(method = "addSkyPass", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;addPass(Ljava/lang/String;)Lcom/mojang/blaze3d/framegraph/FramePass;"),
            cancellable = true)
    private void sunflower$noSky(CallbackInfo ci) {
        if (this.sunflower$isTracing()) {
            ci.cancel();
        }
    }

    @WrapWithCondition(method = "submitFeatures", at = {
            @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;submitEntities(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"),
            @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;submitBlockEntities(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V")})
    private boolean sunflower$noModels(LevelRenderer self, PoseStack poseStack, LevelRenderState state,
                                       SubmitNodeCollector collector) {
        return !this.sunflower$isTracing();
    }

    @WrapWithCondition(method = "submitFeatures", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/state/level/ParticlesRenderState;submit(Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private boolean sunflower$noParticles(ParticlesRenderState particles, SubmitNodeCollector collector,
                                          CameraRenderState camera) {
        return !this.sunflower$isTracing();
    }

    @WrapWithCondition(method = "submitTransientBlocks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitMovingBlock(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/block/MovingBlockRenderState;I)V"))
    private boolean sunflower$noMovingBlocks(SubmitNodeCollector collector, PoseStack poseStack,
                                             MovingBlockRenderState state, int outlineColor) {
        return !this.sunflower$isTracing();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean sunflower$noWeather(WeatherEffectRenderer weather, WeatherRenderState state,
                                        RenderPass renderPass) {
        return !this.sunflower$isTracing();
    }

    @ModifyExpressionValue(method = {"prepareTranslucents", "executeClassicTransparency"}, at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/renderer/state/OptionsRenderState;cloudStatus:Lnet/minecraft/client/CloudStatus;"))
    private CloudStatus sunflower$noClouds(CloudStatus original) {
        return this.sunflower$isTracing() ? CloudStatus.OFF : original;
    }

    /** Nothing draws translucent terrain in order, so sorting it would be wasted. */
    @Inject(method = "scheduleResort", at = @At("HEAD"), cancellable = true)
    private void sunflower$noResort(CallbackInfo ci) {
        if (this.sunflower$isTracing()) {
            ci.cancel();
        }
    }
}
