package com.synsenetwork.sunflower.client.mixin.client.renderer;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.HandSubmitter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.level.GameType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin implements HandSubmitter {
    @Shadow
    @Final
    public FirstPersonHandsAndItemsRenderer firstPersonHandsAndItemsRenderer;
    @Shadow
    @Final
    private Minecraft minecraft;
    @Shadow
    @Final
    private GameRenderState gameRenderState;
    @Shadow
    @Final
    private RenderTarget mainRenderTarget;

    @Shadow
    private void bobHurt(CameraRenderState camera, PoseStack poses) {
        throw new AssertionError();
    }

    @Shadow
    private void bobView(CameraRenderState camera, PoseStack poses) {
        throw new AssertionError();
    }

    /** The only place that has the projection with view bobbing, hurt tilt and nausea in it. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private void sunflower$captureProjection(CallbackInfo ci, @Local Matrix4f projection) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        renderer.setProjection(projection);
    }

    /** From here on vanilla draws what stays in place on screen, and the traced hands belong where vanilla's go. */
    @Inject(method = "render3dHud", at = @At("HEAD"))
    private void sunflower$endWorld(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.endWorld(this.mainRenderTarget);
        }
    }

    /** Frame generation must not move the HUD with the world behind it, so it gets the picture without. */
    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"))
    private void sunflower$keepPictureWithoutHud(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer == null) {
            return;
        }

        renderer.frameGenerator().keepPictureWithoutHud(
                ((VulkanGpuTexture) this.mainRenderTarget.getColorTexture()).vkImage());
    }

    /** Its many passes would blend layers the traced image already has; without it vanilla needs a single one. */
    @ModifyReturnValue(method = "useImprovedTransparency", at = @At("RETURN"))
    private boolean sunflower$noOrderIndependentTransparency(boolean original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return original && (renderer == null || !renderer.isActive());
    }

    /** The conditions and movements are those of {@code renderItemInHand}. */
    @Override
    public void sunflower$submitHands(PoseStack poses, SubmitNodeCollector collector) {
        CameraRenderState camera = this.gameRenderState.levelRenderState.cameraRenderState;
        PlayerRenderState player = this.gameRenderState.levelRenderState.playerRenderState;
        boolean isShown = player.hasPlayer
                && player.firstPersonHandsAndItems != null
                && this.gameRenderState.optionsRenderState.cameraType.isFirstPerson()
                && !camera.entityRenderState.isSleeping
                && !this.gameRenderState.guiRenderState.isHudHidden
                && this.minecraft.gameMode.getPlayerMode() != GameType.SPECTATOR;
        if (!isShown) {
            return;
        }

        poses.pushPose();
        this.bobHurt(camera, poses);
        if (this.gameRenderState.optionsRenderState.bobView) {
            this.bobView(camera, poses);
        }
        this.firstPersonHandsAndItemsRenderer.submitHandsWithItems(camera.cameraEntityPartialTicks, poses, collector,
                player, player.firstPersonHandsAndItems);
        poses.popPose();
    }

    /** Leaves vanilla only what the traced hands lack, such as the names on a map. */
    @ModifyArg(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V"))
    private SubmitNodeCollector sunflower$noTracedHands(SubmitNodeCollector collector) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.tracesHands()
                ? renderer.dynamic().overlayCollector(collector)
                : collector;
    }
}
