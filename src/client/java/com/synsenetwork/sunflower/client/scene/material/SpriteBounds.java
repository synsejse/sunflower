package com.synsenetwork.sunflower.client.scene.material;

import net.minecraft.client.renderer.texture.SpriteContents;

/**
 * The smallest box around all texels of a texture that aren't empty, in any frame of its animation. As shares of the
 * width and height, from the top left.
 *
 * @param coverage share of all texels that aren't empty
 */
public record SpriteBounds(float minX, float minY, float maxX, float maxY, float coverage) {
    public static final SpriteBounds WHOLE = new SpriteBounds(0, 0, 1, 1, 1);

    /** Implemented by all of vanilla's {@link SpriteContents}. Never changes, and is safe to call from any thread. */
    public interface Holder {
        SpriteBounds sunflower$bounds();
    }

    /** Reads the image, which vanilla closes with the atlas. */
    public static SpriteBounds of(SpriteContents sprite) {
        if (sprite.transparency().isOpaque()) {
            return WHOLE;
        }

        int minX = sprite.width();
        int minY = sprite.height();
        int maxX = 0;
        int maxY = 0;
        int texels = 0;
        int filled = 0;
        for (int frame : sprite.getUniqueFrames()) {
            texels += sprite.width() * sprite.height();
            for (int y = 0; y < sprite.height(); y++) {
                for (int x = 0; x < sprite.width(); x++) {
                    if (sprite.isTransparent(frame, x, y)) {
                        continue;
                    }
                    filled++;
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x + 1);
                    maxY = Math.max(maxY, y + 1);
                }
            }
        }
        return new SpriteBounds((float) minX / sprite.width(), (float) minY / sprite.height(),
                (float) maxX / sprite.width(), (float) maxY / sprite.height(), (float) filled / texels);
    }
}
