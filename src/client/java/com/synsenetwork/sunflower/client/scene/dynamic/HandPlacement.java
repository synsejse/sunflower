package com.synsenetwork.sunflower.client.scene.dynamic;

import org.joml.Matrix4fc;

/**
 * From vanilla's submitted poses to the traced hands. The scale affects positions only. Lift each layer along
 * its rotated normal in world units before fitting the hand projection to the picture.
 */
public record HandPlacement(Matrix4fc position, Matrix4fc rotation, Matrix4fc projection) {
}
