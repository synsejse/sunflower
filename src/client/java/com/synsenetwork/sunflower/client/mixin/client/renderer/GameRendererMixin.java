package com.synsenetwork.sunflower.client.mixin.client.renderer;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.scene.dynamic.DynamicScene;
import com.synsenetwork.sunflower.client.scene.dynamic.HandSubmitter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.level.GameType;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps the traced picture and the hand and HUD passes on the same projection and submission order. */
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
    @Final
    private SubmitNodeStorage handAndScreenSubmitNodeStorage;
    @Shadow
    @Final
    private Projection hudProjection;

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

    /**
     * From here on vanilla draws what stays in place on screen: its own hands, effects like fire before the eyes, the
     * crosshair of F3, and later the HUD. Frame generation must only move the world, and the traced hands belong
     * where vanilla's go.
     */
    @Inject(method = "render3dHud", at = @At("HEAD"))
    private void sunflower$endWorld(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.output.endWorld(this.mainRenderTarget);
        }
    }

    /** Also in frames without a world, which {@code render3dHud} is left out of. */
    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"))
    private void sunflower$endFrameWorld(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null) {
            renderer.output.frameGenerator.endWorld();
        }
    }

    /** Its many passes would blend layers the traced image already has; without it vanilla needs a single one. */
    @ModifyReturnValue(method = "useImprovedTransparency", at = @At("RETURN"))
    private boolean sunflower$noOrderIndependentTransparency(boolean original) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return original && (renderer == null || !renderer.isActive());
    }

    /** The conditions and movements are those of {@code renderItemInHand}. */
    @Override
    public @Nullable Projection sunflower$handProjection() {
        CameraRenderState camera = this.gameRenderState.levelRenderState.cameraRenderState;
        PlayerRenderState player = this.gameRenderState.levelRenderState.playerRenderState;
        boolean isShown = player.hasPlayer
                && player.firstPersonHandsAndItems != null
                && this.gameRenderState.optionsRenderState.cameraType.isFirstPerson()
                && !camera.entityRenderState.isSleeping
                && !this.gameRenderState.guiRenderState.isHudHidden
                && this.minecraft.gameMode.getPlayerMode() != GameType.SPECTATOR;
        return isShown ? this.hudProjection : null;
    }

    @Override
    public void sunflower$submitHands(DynamicScene scene) {
        CameraRenderState camera = this.gameRenderState.levelRenderState.cameraRenderState;
        PlayerRenderState player = this.gameRenderState.levelRenderState.playerRenderState;
        PoseStack poses = new PoseStack();
        poses.mulPose(camera.viewRotationMatrix.invert(new Matrix4f()));
        this.bobHurt(camera, poses);
        if (this.gameRenderState.optionsRenderState.bobView) {
            this.bobView(camera, poses);
        }
        this.firstPersonHandsAndItemsRenderer.submitHandsWithItems(camera.cameraEntityPartialTicks, poses,
                scene.collector(this.handAndScreenSubmitNodeStorage), player, player.firstPersonHandsAndItems);
    }

    /** Screen effects have their own pass. Only open the hand pass if capture left vanilla overlays to draw. */
    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void sunflower$skipEmptyHands(CallbackInfo ci) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.tracesHands()
                && this.handAndScreenSubmitNodeStorage.getSubmitsPerOrder().isEmpty()
                && this.handAndScreenSubmitNodeStorage.seeThrough().isEmpty()) {
            ci.cancel();
        }
    }

    @WrapWithCondition(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems("
                    + "FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;"
                    + "Lnet/minecraft/client/renderer/state/level/PlayerRenderState;"
                    + "Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V"))
    private boolean sunflower$submitVanillaHands(FirstPersonHandsAndItemsRenderer hands, float partialTick,
                                                  PoseStack poses, SubmitNodeCollector collector,
                                                  PlayerRenderState player, FirstPersonHandsAndItemsRenderState items) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer == null || !renderer.tracesHands();
    }
}
