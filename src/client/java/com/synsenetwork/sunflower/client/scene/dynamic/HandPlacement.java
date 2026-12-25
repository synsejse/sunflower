package com.synsenetwork.sunflower.client.scene.dynamic;

import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/**
 * From vanilla's submitted poses to the traced hands. The scale affects positions only. Lift each layer along
 * its rotated normal in world units before fitting the hand projection to the picture. The finished primitives
 * give the bounds of this frame's hand pass before their corners are repeated for the triangles.
 */
public final class HandPlacement {
    /** Closer to the plane through the camera than this, a vertex shows up anywhere on screen. */
    private static final float MIN_CLIP_W = 1e-3f;

    final Matrix4fc position;
    final Matrix4fc rotation;
    private final Matrix4fc projection;
    private final Matrix4fc worldToClip;
    private final Vector3f vertex = new Vector3f();
    private final Vector4f clip = new Vector4f();
    private float minX = Float.POSITIVE_INFINITY;
    private float minY = Float.POSITIVE_INFINITY;
    private float maxX = Float.NEGATIVE_INFINITY;
    private float maxY = Float.NEGATIVE_INFINITY;
    private boolean behindCamera;

    public HandPlacement(Matrix4fc position, Matrix4fc rotation, Matrix4fc projection, Matrix4fc worldToClip) {
        this.position = position;
        this.rotation = rotation;
        this.projection = projection;
        this.worldToClip = worldToClip;
    }

    /** Fits finished vertices to the picture, from the first given one up to the end. */
    void project(int[] vertices, int first, int end) {
        for (int i = first; i < end; i++) {
            int offset = i * DynamicMesh.VERTEX_INTS;
            this.projection.transformPosition(this.vertex.set(
                    Float.intBitsToFloat(vertices[offset]),
                    Float.intBitsToFloat(vertices[offset + 1]),
                    Float.intBitsToFloat(vertices[offset + 2])));
            vertices[offset] = Float.floatToRawIntBits(this.vertex.x);
            vertices[offset + 1] = Float.floatToRawIntBits(this.vertex.y);
            vertices[offset + 2] = Float.floatToRawIntBits(this.vertex.z);

            this.worldToClip.transform(this.clip.set(this.vertex, 1));
            if (this.clip.w < MIN_CLIP_W) {
                this.behindCamera = true;
                continue;
            }
            float x = this.clip.x / this.clip.w;
            float y = this.clip.y / this.clip.w;
            this.minX = Math.min(this.minX, x);
            this.maxX = Math.max(this.maxX, x);
            this.minY = Math.min(this.minY, y);
            this.maxY = Math.max(this.maxY, y);
        }
    }

    /** One pixel of padding for partial coverage. A corner behind the camera can span the whole display. */
    public @Nullable HandArea area(int width, int height) {
        if (this.behindCamera) {
            return new HandArea(0, 0, width, height);
        }
        if (this.minX > this.maxX) {
            return null;
        }

        int left = Math.max((int) Math.floor((this.minX * 0.5f + 0.5f) * width) - 1, 0);
        int bottom = Math.max((int) Math.floor((this.minY * 0.5f + 0.5f) * height) - 1, 0);
        int right = Math.min((int) Math.ceil((this.maxX * 0.5f + 0.5f) * width) + 1, width);
        int top = Math.min((int) Math.ceil((this.maxY * 0.5f + 0.5f) * height) + 1, height);
        if (right <= left || top <= bottom) {
            return null;
        }
        return new HandArea(left, bottom, right - left, top - bottom);
    }
}
