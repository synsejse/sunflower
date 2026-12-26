package com.synsenetwork.sunflower.client.scene.material;

import com.mojang.blaze3d.platform.NativeImage;
import com.synsenetwork.sunflower.client.mixin.client.renderer.texture.SpriteContentsAccessor;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.util.ARGB;

/**
 * What meshing has to know of a texture without looking at its image: the smallest box around all texels that aren't
 * empty, in any frame of its animation. As shares of the width and height, from the top left.
 *
 * @param coverage share of all texels that aren't empty
 * @param color    average of those in the first frame, as 0xRRGGBB
 * @param tipColor the same of the upper half of that box, where plants bloom
 */
public record SpriteSummary(float minX, float minY, float maxX, float maxY, float coverage, int color, int tipColor) {
    /** Enough to know the color of a texture, however large those of a resource pack are. */
    private static final int MAX_SAMPLES_PER_SIDE = 16;

    /** Implemented by all of vanilla's {@link SpriteContents}. Never changes, and is safe to call from any thread. */
    public interface Holder {
        SpriteSummary sunflower$summary();
    }

    /** Reads the image, which vanilla closes with the atlas. */
    public static SpriteSummary of(SpriteContents sprite) {
        if (sprite.transparency().isOpaque()) {
            return new SpriteSummary(0, 0, 1, 1, 1, averageColor(sprite, 0, 1), averageColor(sprite, 0, 0.5F));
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
        float top = (float) minY / sprite.height();
        float bottom = (float) maxY / sprite.height();
        return new SpriteSummary((float) minX / sprite.width(), top, (float) maxX / sprite.width(), bottom,
                (float) filled / texels, averageColor(sprite, 0, 1), averageColor(sprite, top, (top + bottom) / 2));
    }

    /** Between two heights, as shares from the top. Empty texels don't count. */
    private static int averageColor(SpriteContents sprite, float top, float bottom) {
        NativeImage image = ((SpriteContentsAccessor) sprite).sunflower$originalImage();
        int columns = Math.min(sprite.width(), MAX_SAMPLES_PER_SIDE);
        int rows = Math.min(sprite.height(), MAX_SAMPLES_PER_SIDE);
        int red = 0;
        int green = 0;
        int blue = 0;
        int alpha = 0;
        for (int row = Math.round(top * rows); row < bottom * rows; row++) {
            for (int column = 0; column < columns; column++) {
                int texel = image.getPixel(column * sprite.width() / columns, row * sprite.height() / rows);
                red += ARGB.red(texel) * ARGB.alpha(texel);
                green += ARGB.green(texel) * ARGB.alpha(texel);
                blue += ARGB.blue(texel) * ARGB.alpha(texel);
                alpha += ARGB.alpha(texel);
            }
        }
        return alpha == 0 ? 0 : red / alpha << 16 | green / alpha << 8 | blue / alpha;
    }
}
