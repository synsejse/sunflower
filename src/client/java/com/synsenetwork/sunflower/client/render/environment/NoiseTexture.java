package com.synsenetwork.sunflower.client.render.environment;

import com.mojang.blaze3d.platform.NativeImage;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCopyMemoryToImageInfo;
import org.lwjgl.vulkan.VkMemoryToImageCopy;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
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

    private final SunflowerVulkanContext ctx;
    private final SunflowerImage image;
    private final long sampler;
    private boolean closed;

    /** @param file {@link #NOISE} or {@link #WAVES} */
    public NoiseTexture(SunflowerVulkanContext ctx, String file) {
        this.ctx = ctx;
        try (NativeImage pixels = this.read(DIRECTORY + file)) {
            // NativeImage holds its pixels in this order.
            this.image = new SunflowerImage(ctx, file, VK14.VK_FORMAT_R8G8B8A8_UNORM,
                    pixels.getWidth(), pixels.getHeight(),
                    VK14.VK_IMAGE_USAGE_SAMPLED_BIT | VK14.VK_IMAGE_USAGE_HOST_TRANSFER_BIT);
            this.upload(pixels);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Addresses repeat by default.
            LongBuffer pSampler = stack.mallocLong(1);
            ctx.check(VK14.vkCreateSampler(ctx.vkDevice(), VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(VK14.VK_FILTER_LINEAR)
                    .minFilter(VK14.VK_FILTER_LINEAR), null, pSampler), "Failed to create noise sampler");
            this.sampler = pSampler.get(0);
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

    private void upload(NativeImage pixels) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryToImageCopy.Buffer region = VkMemoryToImageCopy.calloc(1, stack)
                    .sType$Default().pHostPointer(pixels.getPointer());
            region.imageSubresource().aspectMask(VK14.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.imageExtent().set(this.image.width, this.image.height, 1);

            VkCopyMemoryToImageInfo info = VkCopyMemoryToImageInfo.calloc(stack).sType$Default()
                    .dstImage(this.image.handle)
                    .dstImageLayout(VK14.VK_IMAGE_LAYOUT_GENERAL)
                    .pRegions(region);
            this.ctx.check(VK14.vkCopyMemoryToImage(this.ctx.vkDevice(), info),
                    "Failed to copy noise into its image");
        }
    }

    public void write(DescriptorSets descriptors, int frame, int binding) {
        descriptors.image(frame, binding, this.image.view, this.sampler);
    }

    public void write(PassDescriptors descriptors, int binding) {
        descriptors.image(binding, this.image.view, this.sampler);
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.image.close();
        this.ctx.queueForDestroy(() -> VK14.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
