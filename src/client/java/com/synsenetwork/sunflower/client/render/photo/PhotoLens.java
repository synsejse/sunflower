package com.synsenetwork.sunflower.client.render.photo;

import com.synsenetwork.sunflower.client.render.frame.CameraView;
import org.joml.Vector2fc;

/**
 * The opening that light enters the camera through. Every frame of a long exposure looks through another point of it,
 * so that only what is at the focus distance stays in place and everything else blurs.
 *
 * @param diameterCm    0 for a pinhole, with which all of the picture is sharp
 * @param focusDistance in blocks along the view axis
 */
public record PhotoLens(float diameterCm, float focusDistance) {
    private static final float BLOCKS_PER_CM = 0.01F;

    /** Whether both give the same picture. */
    public boolean matches(PhotoLens other) {
        return this.equals(other) || this.diameterCm == 0 && other.diameterCm == 0;
    }

    /** @param point on the unit disc */
    public CameraView through(Vector2fc point, CameraView view) {
        if (this.diameterCm == 0) {
            return view;
        }

        float radius = this.diameterCm / 2 * BLOCKS_PER_CM;
        return view.throughLens(point.x() * radius, point.y() * radius, this.focusDistance);
    }
}
