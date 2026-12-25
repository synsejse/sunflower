package com.synsenetwork.sunflower.client.render.photo;

import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * The player in a photo.
 *
 * @param turnDegrees    clockwise from above, away from how they stand in the world
 * @param looksAtCamera as far as their neck turns
 */
public record PhotoPlayer(boolean isShown, PhotoPose pose, float turnDegrees, boolean looksAtCamera) {
    static final PhotoPlayer IN_GAME = new PhotoPlayer(true, PhotoPose.IN_GAME, 0, false);

    private static final float MAX_HEAD_YAW = 80;
    private static final float MAX_HEAD_PITCH = 60;

    public PhotoPlayer shown(boolean isShown) {
        return new PhotoPlayer(isShown, this.pose, this.turnDegrees, this.looksAtCamera);
    }

    public PhotoPlayer inPose(PhotoPose pose) {
        return new PhotoPlayer(this.isShown, pose, this.turnDegrees, this.looksAtCamera);
    }

    public PhotoPlayer turned(float degrees) {
        return new PhotoPlayer(this.isShown, this.pose, degrees, this.looksAtCamera);
    }

    public PhotoPlayer lookingAtCamera(boolean looksAtCamera) {
        return new PhotoPlayer(this.isShown, this.pose, this.turnDegrees, looksAtCamera);
    }

    /** @param camera where it is in the world */
    void apply(AvatarRenderState state, Vec3 camera) {
        this.pose.apply(state);
        state.bodyRot += this.turnDegrees;
        if (!this.looksAtCamera || !this.pose.isUpright()) {
            return;
        }

        Vec3 way = camera.subtract(state.x, state.y + state.eyeHeight, state.z);
        double yaw = Math.toDegrees(Math.atan2(-way.x, way.z));
        double pitch = Math.toDegrees(Math.atan2(-way.y, way.horizontalDistance()));
        state.yRot = (float) Math.clamp(Mth.wrapDegrees(yaw - state.bodyRot), -MAX_HEAD_YAW, MAX_HEAD_YAW);
        state.xRot = (float) Math.clamp(pitch, -MAX_HEAD_PITCH, MAX_HEAD_PITCH);
    }
}
