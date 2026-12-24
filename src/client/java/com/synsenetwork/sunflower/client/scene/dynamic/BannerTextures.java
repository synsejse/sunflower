package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.platform.NativeImage;
import com.synsenetwork.sunflower.client.mixin.client.renderer.texture.SpriteContentsAccessor;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.util.ARGB;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BannerPatternLayers;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The banners and shields in view, each design as one texture. Vanilla blends its patterns over each other as layers
 * of the model, but a ray only finds the outermost one.
 */
final class BannerTextures implements AutoCloseable {
    /** That of vanilla's {@code BannerRenderer}. */
    private static final int MAX_PATTERNS = 16;

    private final Map<Design, DynamicTexture> textures = new HashMap<>();
    private final Set<Design> inView = new HashSet<>();

    /** Drops the designs that the last frame didn't show. */
    void beginFrame() {
        this.textures.entrySet().removeIf(entry -> {
            if (this.inView.contains(entry.getKey())) {
                return false;
            }

            entry.getValue().close();
            return true;
        });
        this.inView.clear();
    }

    DynamicTexture of(SpriteGetter sprites, boolean isBanner, DyeColor baseColor, BannerPatternLayers patterns) {
        SpriteId cloth = isBanner ? Sheets.BANNER_PATTERN_BASE : Sheets.SHIELD_PATTERN_BASE;
        Design design = new Design(sprites.get(cloth), baseColor, patterns);
        this.inView.add(design);
        return this.textures.computeIfAbsent(design, _ -> this.paint(sprites, isBanner, design));
    }

    private DynamicTexture paint(SpriteGetter sprites, boolean isBanner, Design design) {
        SpriteContents cloth = design.cloth.contents();
        DynamicTexture texture = new DynamicTexture("sunflower banner", cloth.width(), cloth.height(), true);
        NativeImage pixels = texture.getPixels();
        this.blend(pixels, cloth, design.baseColor);

        List<BannerPatternLayers.Layer> layers = design.patterns.layers();
        for (BannerPatternLayers.Layer layer : layers.subList(0, Math.min(layers.size(), MAX_PATTERNS))) {
            SpriteId sprite = isBanner
                    ? Sheets.getBannerSprite(layer.pattern()) : Sheets.getShieldSprite(layer.pattern());
            this.blend(pixels, sprites.get(sprite).contents(), layer.color());
        }
        texture.upload();
        return texture;
    }

    private void blend(NativeImage pixels, SpriteContents pattern, DyeColor color) {
        NativeImage image = ((SpriteContentsAccessor) pattern).sunflower$originalImage();
        int width = pixels.getWidth();
        int height = pixels.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                // Resource packs may have patterns of different sizes.
                int texel = image.getPixel(x * pattern.width() / width, y * pattern.height() / height);
                int dyed = ARGB.multiply(texel, color.getTextureDiffuseColor());
                pixels.setPixel(x, y, ARGB.alphaBlend(pixels.getPixel(x, y), dyed));
            }
        }
    }

    @Override
    public void close() {
        this.textures.values().forEach(DynamicTexture::close);
        this.textures.clear();
        this.inView.clear();
    }

    /** @param cloth the sprite below the patterns, a new one after resource packs have changed */
    private record Design(TextureAtlasSprite cloth, DyeColor baseColor, BannerPatternLayers patterns) {
    }
}
