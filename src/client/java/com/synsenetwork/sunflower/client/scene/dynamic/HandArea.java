package com.synsenetwork.sunflower.client.scene.dynamic;

/**
 * The part of the display that the player's hands are in: the pixel at its corner and its size. Row 0 is the bottom
 * one, as in all of vanilla's targets.
 */
public record HandArea(int x, int y, int width, int height) {
}
