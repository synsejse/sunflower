package com.synsenetwork.sunflower.client.render;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/**
 * Where a frame was seen from. Everything but {@code camera} is relative to it.
 *
 * @param worldToClip with vanilla's view bobbing, hurt tilt and nausea
 * @param eye         where camera rays start, which view bobbing moves off the camera position
 * @param forward     the axis that depth is linear along
 */
record CameraView(Vec3 camera, Matrix4f worldToClip, Matrix4f clipToWorld, Vector3f eye, Vector3f forward) {
    /** The same place, looking elsewhere: {@code turn} rotates the world around the eye, against the camera. */
    CameraView turned(Quaternionfc turn) {
        Matrix4f turnedToClip = this.worldToClip.translate(this.eye, new Matrix4f())
                .rotate(turn)
                .translate(-this.eye.x, -this.eye.y, -this.eye.z);
        return new CameraView(this.camera, turnedToClip, turnedToClip.invert(new Matrix4f()), this.eye,
                turn.transformInverse(this.forward, new Vector3f()));
    }

    /**
     * The same view with more around it. Each scale is the larger picture's size over the old one's in pixels, so that
     * one pixel still covers the same angle.
     */
    CameraView widened(float scaleX, float scaleY) {
        Matrix4f widened = new Matrix4f().scaling(1 / scaleX, 1 / scaleY, 1).mul(this.worldToClip);
        return new CameraView(this.camera, widened, widened.invert(new Matrix4f()), this.eye, this.forward);
    }

    static CameraView of(Matrix4fc projection, CameraRenderState state) {
        Matrix4f worldToClip = projection.mul(state.viewRotationMatrix, new Matrix4f());
        Matrix4f clipToWorld = worldToClip.invert(new Matrix4f());

        // All rays meet in one point, and w grows along the view axis, whatever effects the projection contains.
        Vector3f eye = new Vector3f(clipToWorld.m20(), clipToWorld.m21(), clipToWorld.m22()).div(clipToWorld.m23());
        Vector3f forward = new Vector3f(worldToClip.m03(), worldToClip.m13(), worldToClip.m23()).normalize();
        return new CameraView(state.pos, worldToClip, clipToWorld, eye, forward);
    }
}
