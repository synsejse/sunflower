package com.synsenetwork.sunflower.client.render.frame;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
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
public record CameraView(Vec3 camera, Matrix4f worldToClip, Matrix4f clipToWorld, Vector3f eye, Vector3f forward) {
    /** The same place, looking elsewhere: {@code turn} rotates the world around the eye, against the camera. */
    public CameraView turned(Quaternionfc turn) {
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
    public CameraView widened(float scaleX, float scaleY) {
        Matrix4f widened = new Matrix4f().scaling(1 / scaleX, 1 / scaleY, 1).mul(this.worldToClip);
        return new CameraView(this.camera, widened, widened.invert(new Matrix4f()), this.eye, this.forward);
    }

    /**
     * The view from another point of a lens around the eye, that many blocks to its right and above it. What is
     * {@code focusDistance} along {@link #forward} stays at the same place in the picture, and nothing else does.
     */
    public CameraView throughLens(float right, float up, float focusDistance) {
        Matrix4f worldToView = this.worldToView(this.camera);
        Matrix4f viewToWorld = this.viewToWorld();
        // The eye looks along -z.
        Matrix4f shear = new Matrix4f()
                .m20(-right / focusDistance).m21(-up / focusDistance)
                .m30(-right).m31(-up);
        Matrix4f shearedToClip = this.worldToClip.mul(viewToWorld, new Matrix4f()).mul(shear).mul(worldToView);
        return new CameraView(this.camera, shearedToClip, shearedToClip.invert(new Matrix4f()),
                viewToWorld.transformPosition(right, up, 0, new Vector3f()), this.forward);
    }

    /**
     * The rigid part of {@link #worldToClip}, right-handed and looking along -z, from positions relative to
     * {@code origin}. Vanilla mixes bobbing and tilt into its projection; here they move and turn the view instead.
     */
    public Matrix4f worldToView(Vec3 origin) {
        Vector3f up = new Vector3f(this.worldToClip.m01(), this.worldToClip.m11(), this.worldToClip.m21());
        up.sub(this.forward.mul(up.dot(this.forward), new Vector3f())).normalize();
        Vector3f right = this.forward.cross(up, new Vector3f());

        Matrix4f rotation = new Matrix4f(
                right.x, up.x, -this.forward.x, 0,
                right.y, up.y, -this.forward.y, 0,
                right.z, up.z, -this.forward.z, 0,
                0, 0, 0, 1);
        Vector3f eyeFromOrigin = this.camera.subtract(origin).toVector3f().add(this.eye);
        return rotation.translate(eyeFromOrigin.negate());
    }

    /**
     * What remains of {@link #worldToClip} without {@link #worldToView}: a plain perspective projection, except that
     * nausea also skews it. Its y row is negated, because NRD takes row 0 of an image for the top one.
     */
    public Matrix4f viewToNrdClip() {
        return new Matrix4f().scaling(1, -1, 1).mul(this.worldToClip).mul(this.viewToWorld());
    }

    /**
     * The planes and the angle of that projection.
     *
     * @param verticalAngle of the whole picture, in radians
     */
    public record Lens(float nearDistance, float farDistance, float verticalAngle) {
    }

    public Lens lens() {
        // Vanilla's reverse-Z projection: depth is near * (far - z) / ((far - near) * z).
        Matrix4f viewToClip = this.worldToClip.mul(this.viewToWorld(), new Matrix4f());
        float nearDistance = viewToClip.m32() / (viewToClip.m22() + 1);
        float farDistance = viewToClip.m32() / viewToClip.m22();
        float verticalAngle = 2 * (float) Math.atan(1 / viewToClip.m11());
        return new Lens(nearDistance, farDistance, verticalAngle);
    }

    /** From a view space as that of {@link #worldToView} to positions relative to {@link #camera}. */
    public Matrix4f viewToWorld() {
        return this.worldToView(this.camera).invertAffine();
    }

    /**
     * Moves what {@link #viewToWorld} has put before the camera to where it shows up on screen at the same place as
     * with a projection of its own. That stretches it as much as the two fields of view differ.
     */
    public Matrix4f fromOverlay(Matrix4fc overlayProjection) {
        Matrix3f overlayToWorld = this.screenRows(this.worldToClip).invert().mul(this.screenRows(overlayProjection));
        Matrix3f worldToView = this.worldToView(this.camera).get3x3(new Matrix3f());
        return new Matrix4f().translation(this.eye)
                .mul(new Matrix4f(overlayToWorld.mul(worldToView)))
                .translate(-this.eye.x, -this.eye.y, -this.eye.z);
    }

    /** What decides where a direction ends up on screen: x, y and w of clip space. */
    private Matrix3f screenRows(Matrix4fc toClip) {
        return new Matrix3f(
                toClip.m00(), toClip.m01(), toClip.m03(),
                toClip.m10(), toClip.m11(), toClip.m13(),
                toClip.m20(), toClip.m21(), toClip.m23());
    }

    public static CameraView of(Matrix4fc projection, CameraRenderState state) {
        Matrix4f worldToClip = projection.mul(state.viewRotationMatrix, new Matrix4f());
        Matrix4f clipToWorld = worldToClip.invert(new Matrix4f());

        // All rays meet in one point, and w grows along the view axis, whatever effects the projection contains.
        Vector3f eye = new Vector3f(clipToWorld.m20(), clipToWorld.m21(), clipToWorld.m22()).div(clipToWorld.m23());
        Vector3f forward = new Vector3f(worldToClip.m03(), worldToClip.m13(), worldToClip.m23()).normalize();
        return new CameraView(state.pos, worldToClip, clipToWorld, eye, forward);
    }
}
