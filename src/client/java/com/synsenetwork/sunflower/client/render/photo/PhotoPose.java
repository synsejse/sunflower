package com.synsenetwork.sunflower.client.render.photo;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;

/** What the player does in the photo, made up of what vanilla's model knows. */
public enum PhotoPose {
    IN_GAME, STANDING, SNEAKING, SITTING, LYING, WAVING, RUNNING, SWIMMING, GLIDING;

    /** Of the player's model, in blocks. Vanilla draws it a little smaller than a block of 16 pixels. */
    private static final float PIXEL = 0.9375F / 16;
    /** From the ground up to the thighs of someone who stands. */
    private static final float SEAT_HEIGHT = 10 * PIXEL;
    /** From the middle of the body to its back. */
    private static final float BACK_DEPTH = 2 * PIXEL;
    /** Of vanilla's fastest swing of arms and legs. */
    private static final float RUNNING_STRIDE = 0.8F;
    /** In degrees. */
    private static final float RUNNING_CAPE = 60;
    private static final float GLIDING_TICKS = 20;

    /** Whether the head can turn on its own. */
    boolean isUpright() {
        return this != LYING && this != SWIMMING && this != GLIDING;
    }

    void apply(AvatarRenderState state) {
        if (this == IN_GAME) {
            return;
        }

        this.stand(state);
        switch (this) {
            case SNEAKING -> state.isCrouching = true;
            case SITTING -> {
                state.isPassenger = true;
                state.y -= SEAT_HEIGHT * state.scale;
            }
            case LYING -> {
                state.pose = Pose.SLEEPING;
                state.y += BACK_DEPTH * state.scale;
            }
            case WAVING -> {
                // As if throwing a trident, straight up.
                if (state.mainArm == HumanoidArm.RIGHT) {
                    state.rightArmPose = HumanoidModel.ArmPose.THROW_TRIDENT;
                } else {
                    state.leftArmPose = HumanoidModel.ArmPose.THROW_TRIDENT;
                }
            }
            case RUNNING -> {
                state.walkAnimationSpeed = RUNNING_STRIDE;
                state.capeLean = RUNNING_CAPE;
            }
            case SWIMMING -> {
                state.isVisuallySwimming = true;
                state.swimAmount = 1;
            }
            case GLIDING -> {
                state.isFallFlying = true;
                state.fallFlyingTimeInTicks = GLIDING_TICKS;
                state.xRot = 0;
                // As ElytraAnimationState opens the wings.
                state.elytraRotX = (float) Math.PI / 9;
                state.elytraRotZ = (float) -Math.PI / 2;
            }
            default -> {
            }
        }
    }

    /** Ends whatever the player does in the game, apart from using an item. */
    private void stand(AvatarRenderState state) {
        state.pose = Pose.STANDING;
        state.isCrouching = false;
        state.isPassenger = false;
        state.isVisuallySwimming = false;
        state.isFallFlying = false;
        state.isAutoSpinAttack = false;
        state.shouldApplyFlyingYRot = false;
        state.swimAmount = 0;
        state.speedValue = 1;
        state.walkAnimationPos = 0;
        state.walkAnimationSpeed = 0;
        state.currentSwing = null;
        state.swingAnimation = 0;
        state.capeFlap = 0;
        state.capeLean = 0;
        state.capeLean2 = 0;
    }
}
