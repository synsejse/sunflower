package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.platform.NativeImage;
import com.synsenetwork.sunflower.Sunflower;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * The textures of dying dragons, with holes wherever vanilla's {@code entity.fsh} would look their mask up and find
 * that they have dissolved. Rays then only need the alpha test that they do anyway.
 */
final class DissolvedTextures {
    private final PaintedTextures<Dissolved> textures = new PaintedTextures<>();
    /** The images that the textures are painted from, for as long as there are any. */
    private final Map<Identifier, NativeImage> sources = new HashMap<>();

    void beginFrame() {
        this.textures.beginFrame();
        if (this.textures.isEmpty()) {
            this.closeSources();
        }
    }

    /**
     * @param mask      texels go in the order of its alpha, the most opaque first
     * @param remaining the alpha that vanilla draws the model with, from 255 down to 0
     */
    DynamicTexture of(Identifier whole, Identifier mask, int remaining) {
        Dissolved dissolved = new Dissolved(whole, mask, remaining);
        return this.textures.of(dissolved, () -> this.paint(dissolved));
    }

    private DynamicTexture paint(Dissolved dissolved) {
        NativeImage whole = this.sources.computeIfAbsent(dissolved.whole, this::read);
        NativeImage mask = this.sources.computeIfAbsent(dissolved.mask, this::read);
        int width = whole.getWidth();
        int height = whole.getHeight();

        DynamicTexture texture = new DynamicTexture("sunflower dissolved", width, height, false);
        NativeImage pixels = texture.getPixels();
        for (int y = 0; y < height; y++) {
            int maskY = y * mask.getHeight() / height;
            for (int x = 0; x < width; x++) {
                int maskAlpha = mask.getPixel(x * mask.getWidth() / width, maskY) >>> 24;
                pixels.setPixel(x, y, dissolved.remaining < maskAlpha ? 0 : whole.getPixel(x, y));
            }
        }
        texture.upload();
        return texture;
    }

    /** Falls back to the same texture as vanilla's {@code TextureManager}. */
    private NativeImage read(Identifier location) {
        try {
            return TextureContents.load(Minecraft.getInstance().getResourceManager(), location).image();
        } catch (IOException e) {
            Sunflower.LOGGER.error("Reading texture {} failed", location, e);
            return TextureContents.createMissing().image();
        }
    }

    private void closeSources() {
        this.sources.values().forEach(NativeImage::close);
        this.sources.clear();
    }

    void clear() {
        this.textures.clear();
        this.closeSources();
    }

    private record Dissolved(Identifier whole, Identifier mask, int remaining) {
    }
}
