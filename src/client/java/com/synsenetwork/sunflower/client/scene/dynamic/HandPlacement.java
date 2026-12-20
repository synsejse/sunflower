package com.synsenetwork.sunflower.client.scene.dynamic;

import org.joml.Matrix4fc;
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
    final Matrix4fc projection;
    private final Matrix4fc worldToClip;
    private final Vector4f clip = new Vector4f();
    private float minX = Float.POSITIVE_INFINITY;
    private float minY = Float.POSITIVE_INFINITY;
    private float maxX = Float.NEGATIVE_INFINITY;
    private float maxY = Float.NEGATIVE_INFINITY;
    private float leftEdge = -1;
    private float rightEdge = 1;
    private boolean behindCamera;

    public HandPlacement(Matrix4fc position, Matrix4fc rotation, Matrix4fc projection, Matrix4fc worldToClip) {
        this.position = position;
        this.rotation = rotation;
        this.projection = projection;
        this.worldToClip = worldToClip;
    }

    /** The two triangles of a quad meet on their diagonal, so their horizontal spans have no gap. */
    void includePrimitive(int[] vertices, int count) {
        if (this.behindCamera) {
            return;
        }

        float left = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY;
        for (int vertex = 0; vertex < count; vertex++) {
            int offset = vertex * DynamicMesh.VERTEX_INTS;
            this.worldToClip.transform(this.clip.set(
                    Float.intBitsToFloat(vertices[offset]),
                    Float.intBitsToFloat(vertices[offset + 1]),
                    Float.intBitsToFloat(vertices[offset + 2]), 1));
            if (this.clip.w < MIN_CLIP_W) {
                this.behindCamera = true;
                return;
            }

            float x = this.clip.x / this.clip.w;
            float y = this.clip.y / this.clip.w;
            left = Math.min(left, x);
            right = Math.max(right, x);
            this.minY = Math.min(this.minY, y);
            this.maxY = Math.max(this.maxY, y);
        }

        this.minX = Math.min(this.minX, left);
        this.maxX = Math.max(this.maxX, right);
        // A primitive across the middle closes the gap, even if none of its vertices lie in it.
        if (left <= 0) {
            this.leftEdge = Math.max(this.leftEdge, right);
        }
        if (right >= 0) {
            this.rightEdge = Math.min(this.rightEdge, left);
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

        int gapStart = (int) Math.ceil((this.leftEdge * 0.5f + 0.5f) * width) + 1;
        int gapEnd = (int) Math.floor((this.rightEdge * 0.5f + 0.5f) * width) - 1;
        return gapStart < gapEnd && gapStart >= left && gapEnd <= right
                ? new HandArea(left, bottom, right - left, top - bottom, gapStart, gapEnd)
                : new HandArea(left, bottom, right - left, top - bottom);
    }
}
