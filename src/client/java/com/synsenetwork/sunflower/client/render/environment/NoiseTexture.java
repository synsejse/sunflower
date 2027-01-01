package com.synsenetwork.sunflower.client.render.environment;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.gpu.pipeline.PassDescriptors;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/**
 * The repeating noise that Complementary Shaders' sky, smoke, storm and beams are made of, for {@code
 * noise_texture.slang}: white noise in red, soft clouds in green and blue noise in blue. And the waves of its water,
 * for {@code water_glass.slang}: their slopes in red and green and their height in alpha.
 */
public final class NoiseTexture implements AutoCloseable {
    public static final String NOISE = "noise.png";
    public static final String WAVES = "cloud-water.png";

    private static final String DIRECTORY = "/assets/sunflower/textures/";

    private final SunflowerImage image;
    private final GpuSampler sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);

    /** @param file {@link #NOISE} or {@link #WAVES} */
    public NoiseTexture(Gpu gpu, String file) {
        try (NativeImage pixels = this.read(DIRECTORY + file)) {
            // NativeImage holds its pixels in this order.
            this.image = new SunflowerImage(gpu, file, PixelFormat.RGBA8,
                    pixels.getWidth(), pixels.getHeight(), ImageUse.CPU_TARGET);
            this.image.write(pixels.getPointer());
        }
    }

    private NativeImage read(String resource) {
        try (InputStream in = NoiseTexture.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new FileNotFoundException(resource);
            }
            return NativeImage.read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void write(DescriptorSets descriptors, int binding) {
        descriptors.image(binding, this.image.view, this.sampler);
    }

    public void write(PassDescriptors descriptors, int binding) {
        descriptors.image(binding, this.image.view, this.sampler);
    }

    @Override
    public void close() {
        this.image.close();
    }
}
