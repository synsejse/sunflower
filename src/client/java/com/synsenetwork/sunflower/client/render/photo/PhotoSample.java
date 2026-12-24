package com.synsenetwork.sunflower.client.render.photo;

import org.joml.Vector2fc;

/**
 * What one frame adds to a long exposure, see {@link LongExposure}.
 *
 * @param jitter     how far off the middle of their pixels the camera rays go, in pixels
 * @param lensPoint  where on the unit disc the frame looks through the {@link PhotoLens}
 * @param isRaw      whether light stays as the rays have found it. Denoisers and what frames share make light smooth,
 *                   but not quite right, and that wouldn't average out.
 * @param weight     how much the frame counts
 * @param keptWeight how much everything before it may count at most
 * @param photoScale {@link PhotoSettings#photoScale}
 * @param takesPhoto whether post-processing makes the picture as large as the photo, which is saved after this frame
 */
public record PhotoSample(Vector2fc jitter, Vector2fc lensPoint, boolean isRaw, float weight, float keptWeight,
                          int photoScale, boolean takesPhoto) {
}
