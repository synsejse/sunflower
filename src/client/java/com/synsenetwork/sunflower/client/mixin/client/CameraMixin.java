package com.synsenetwork.sunflower.client.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.render.photo.PhotoCamera;
import com.synsenetwork.sunflower.client.render.photo.PhotoMode;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow
    @Final
    private static Vector3fc FORWARDS;
    @Shadow
    @Final
    private static Vector3fc UP;
    @Shadow
    @Final
    private static Vector3fc LEFT;
    @Shadow
    @Final
    private Vector3f forwards;
    @Shadow
    @Final
    private Vector3f up;
    @Shadow
    @Final
    private Vector3f left;
    @Shadow
    @Final
    private Quaternionf rotation;
    @Shadow
    private boolean detached;

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    @Shadow
    protected abstract void setPosition(Vec3 position);

    /** {@code null} unless the photo mode decides where the camera is. */
    @Unique
    private static @Nullable PhotoMode sunflower$photoMode() {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        return renderer != null && renderer.photoMode.isOpen() ? renderer.photoMode : null;
    }

    /** Vanilla's camera goes no farther than the player's head, and knows no roll. */
    @Inject(method = "alignWithEntity", at = @At("HEAD"), cancellable = true)
    private void sunflower$placePhotoCamera(float partialTicks, CallbackInfo ci) {
        PhotoMode photoMode = sunflower$photoMode();
        if (photoMode == null) {
            return;
        }

        PhotoCamera camera = photoMode.moveCamera();
        this.setRotation(camera.yaw(), camera.pitch());
        this.rotation.rotateZ((float) -Math.toRadians(camera.roll()));
        FORWARDS.rotate(this.rotation, this.forwards);
        UP.rotate(this.rotation, this.up);
        LEFT.rotate(this.rotation, this.left);
        this.setPosition(camera.position());
        // Only then does vanilla show the player.
        this.detached = photoMode.seesPlayer();
        ci.cancel();
    }

    @Inject(method = "calculateFov", at = @At("HEAD"), cancellable = true)
    private void sunflower$useFieldOfViewOfPhoto(float partialTicks, CallbackInfoReturnable<Float> cir) {
        PhotoMode photoMode = sunflower$photoMode();
        if (photoMode != null) {
            cir.setReturnValue(photoMode.settings().fieldOfView);
        }
    }

    /** Nothing that happens to the player reaches a photo: no swaying, no tilt of a hit, no fire before the eyes. */
    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void sunflower$leavePlayerOutOfPhoto(CameraRenderState state, DeltaTracker deltaTracker, CallbackInfo ci) {
        PhotoMode photoMode = sunflower$photoMode();
        if (photoMode != null) {
            photoMode.freeFromPlayer(state);
        }
    }

    /** The frame warp traces more than the display shows, and entities must not be missing there. */
    @ModifyReturnValue(method = "createProjectionMatrixForCulling", at = @At("RETURN"))
    private Matrix4f sunflower$widenForFrameWarp(Matrix4f projection) {
        SunflowerRenderer renderer = SunflowerRenderer.instance();
        if (renderer != null && renderer.isEnabled()) {
            renderer.output.frameWarp.widenForCulling(projection);
        }
        return projection;
    }
}
