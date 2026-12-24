package com.synsenetwork.sunflower.client.scene.dynamic;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/**
 * The texture of a dying dragon, with holes wherever vanilla's {@code entity.fsh} would look its mask up and find that
 * it has dissolved. Rays then only need the alpha test that they do anyway.
 */
final class DissolvedTexture implements AutoCloseable {
    private final NativeImage whole;
    /** Texels go in the order of its alpha, the most opaque first. */
    private final NativeImage mask;
    private final DynamicTexture texture;
    /** The alpha of the dragon that the holes are for. */
    private int remaining = -1;
    private boolean closed;

    DissolvedTexture(Identifier whole, Identifier mask) {
        this.whole = this.read(whole);
        this.mask = this.read(mask);
        this.texture = new DynamicTexture(() -> "sunflower dissolved " + whole, this.whole.getWidth(),
                this.whole.getHeight(), false);
    }

    private NativeImage read(Identifier location) {
        try (InputStream in = Minecraft.getInstance().getResourceManager().open(location)) {
            return NativeImage.read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @param remaining the alpha that vanilla draws the dragon with, from 255 down to 0 */
    DynamicTexture at(int remaining) {
        if (remaining == this.remaining) {
            return this.texture;
        }

        this.remaining = remaining;
        NativeImage pixels = this.texture.getPixels();
        int width = pixels.getWidth();
        int height = pixels.getHeight();
        for (int y = 0; y < height; y++) {
            int maskY = y * this.mask.getHeight() / height;
            for (int x = 0; x < width; x++) {
                int maskAlpha = this.mask.getPixel(x * this.mask.getWidth() / width, maskY) >>> 24;
                pixels.setPixel(x, y, remaining < maskAlpha ? 0 : this.whole.getPixel(x, y));
            }
        }
        this.texture.upload();
        return this.texture;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.whole.close();
        this.mask.close();
        this.texture.close();
    }
}
