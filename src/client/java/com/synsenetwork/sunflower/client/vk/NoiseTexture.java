package com.synsenetwork.sunflower.client.vk;

import com.mojang.blaze3d.platform.NativeImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.LongBuffer;

/**
 * The repeating noise that Complementary Shaders' sky, smoke, storm and beams are made of, for {@code
 * noise_texture.slang}: white noise in red, soft clouds in green and blue noise in blue. And the waves of its water,
 * for {@code water_glass.slang}: their slopes in red and green and their height in alpha.
 */
public final class NoiseTexture implements AutoCloseable {
    public static final String NOISE = "noise.png";
    public static final String WAVES = "cloud-water.png";

    private static final String DIRECTORY = "/assets/sunflower/textures/";
    private static final int TEXEL_BYTES = 4;

    private final VkContext ctx;
    private final VkImageAlloc image;
    private final long sampler;
    private boolean closed;

    /** @param file {@link #NOISE} or {@link #WAVES} */
    public NoiseTexture(VkContext ctx, String file) {
        this.ctx = ctx;
        try (NativeImage pixels = this.read(DIRECTORY + file)) {
            this.image = new VkImageAlloc(ctx, file, VK12.VK_FORMAT_R8G8B8A8_UNORM,
                    pixels.getWidth(), pixels.getHeight(),
                    VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
            this.upload(pixels);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Addresses repeat by default.
            LongBuffer pSampler = stack.mallocLong(1);
            ctx.check(VK12.vkCreateSampler(ctx.vkDevice(), VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(VK12.VK_FILTER_LINEAR)
                    .minFilter(VK12.VK_FILTER_LINEAR), null, pSampler), "Failed to create noise sampler");
            this.sampler = pSampler.get(0);
        }
    }

    private NativeImage read(String resource) {
        try (var in = NoiseTexture.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new FileNotFoundException(resource);
            }
            return NativeImage.read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void upload(NativeImage pixels) {
        int width = pixels.getWidth();
        int height = pixels.getHeight();
        long sizeBytes = (long) width * height * TEXEL_BYTES;
        try (var staging = VkBufferAlloc.hostVisible(
                this.ctx, "noise upload", sizeBytes, VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)) {
            var out = staging.mapped();
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int argb = pixels.getPixel(x, y);
                    out.put((byte) (argb >> 16)).put((byte) (argb >> 8)).put((byte) argb).put((byte) (argb >>> 24));
                }
            }

            this.ctx.runTransient(cb -> {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    var region = VkBufferImageCopy.calloc(1, stack);
                    region.imageSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                    region.imageExtent().set(width, height, 1);
                    VK12.vkCmdCopyBufferToImage(
                            cb, staging.handle, this.image.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
                }
            });
        }
    }

    public void write(DescriptorSets descriptors, int frame, int binding) {
        descriptors.image(frame, binding, this.image.view, this.sampler);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.image.close();
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
