package com.synsenetwork.sunflower.client.render.photo;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.hdr.HdrOutput;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Writes the pictures of the photo mode into vanilla's folder for screenshots: for SDR as vanilla does, and in HDR10
 * next to that if the player wants it. Render thread only.
 */
public final class PhotoFiles {
    /** Of the image that is read back, with alpha. */
    private static final int CHANNELS = 4;
    private static final int MAX_SAMPLE = 0xFFFF;
    /** The metadata that Java's writer for PNG takes. */
    private static final String PNG_METADATA = "javax_imageio_png_1.0";
    /** Of the chunk cICP, numbered as in ITU-T H.273: Rec. 2020 colors, the PQ curve, RGB, and the full range. */
    private static final byte[] HDR10 = {9, 16, 0, 1};

    private final SunflowerVulkanContext ctx;
    private final HdrOutput hdr;
    /** Those of this session. A file only appears a while after its name was picked. */
    private final Set<String> names = new HashSet<>();

    public PhotoFiles(SunflowerVulkanContext ctx, HdrOutput hdr) {
        this.ctx = ctx;
        this.hdr = hdr;
    }

    /**
     * Outside of the frame's commands, once they have written the picture.
     *
     * @param whenSaved hears from any thread what has become of a file
     */
    public void save(TracedPicture picture, int width, int height, Consumer<Component> whenSaved) {
        Path folder = Minecraft.getInstance().gameDirectory.toPath().resolve("screenshots");
        String time = Util.getFilenameFormattedDateTime();
        String name = time;
        for (int count = 2; Files.exists(folder.resolve(name + ".png")) || !this.names.add(name); count++) {
            name = time + "_" + count;
        }

        this.saveSdr(picture, width, height, name + ".png", whenSaved);
        // The views of a buffer have no highlights.
        if (SunflowerConfig.HANDLER.instance().hdrPhotos && this.hdr.isHdr(picture)) {
            this.saveHdr(picture, width, height, folder.resolve(name + "_hdr.png"), whenSaved);
        }
    }

    private void saveSdr(TracedPicture picture, int width, int height, String file, Consumer<Component> whenSaved) {
        TextureTarget photo =
                new TextureTarget("Sunflower photo", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        long color = ((VulkanGpuTextureView) photo.getColorTextureView()).vkImageView();
        long depth = ((VulkanGpuTextureView) photo.getDepthTextureView()).vkImageView();
        this.ctx.runTransient(cb -> this.hdr.showForFile(cb, picture, color, depth, width, height));

        Screenshot.grab(Minecraft.getInstance().gameDirectory, file, photo, 1, whenSaved);
        photo.destroyBuffers();
    }

    private void saveHdr(TracedPicture picture, int width, int height, Path file, Consumer<Component> whenSaved) {
        int usage = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
        int sampleCount = width * height * CHANNELS;
        SunflowerBuffer copy = SunflowerBuffer.hostReadable(this.ctx, "HDR photo", (long) sampleCount * Short.BYTES,
                VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        try (SunflowerImage backdrop = new SunflowerImage(this.ctx, "HDR photo without highlights",
                     VK12.VK_FORMAT_R8G8B8A8_UNORM, width, height, usage);
             SunflowerImage graded = new SunflowerImage(this.ctx, "graded HDR photo",
                     VK12.VK_FORMAT_R16G16B16A16_SFLOAT, width, height, usage);
             SunflowerImage encoded = new SunflowerImage(this.ctx, "encoded HDR photo",
                     VK12.VK_FORMAT_R16G16B16A16_SFLOAT, width, height,
                     usage | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT)) {
            this.ctx.runTransient(cb -> {
                this.hdr.encodeForFile(cb, picture, backdrop, graded, encoded);
                this.readBack(cb, encoded, copy);
            });
        }

        // That is once the GPU has finished this frame.
        this.ctx.queueForDestroy(() -> {
            short[] samples = new short[sampleCount];
            copy.mapped().asShortBuffer().get(samples);
            copy.close();
            Util.ioPool().execute(() -> whenSaved.accept(this.writeHdr(samples, width, height, file)));
        });
    }

    private void readBack(VkCommandBuffer cb, SunflowerImage image, SunflowerBuffer copy) {
        this.ctx.barriers.computeToCopy(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.imageSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.imageExtent().set(image.width, image.height, 1);
            VK12.vkCmdCopyImageToBuffer(cb, image.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, copy.handle, region);
        }
        this.ctx.barriers.copyToHost(cb);
    }

    /**
     * On vanilla's pool for files.
     *
     * @return what has become of it, in vanilla's words
     */
    private Component writeHdr(short[] halfFloats, int width, int height, Path file) {
        try {
            this.encode(halfFloats);
            this.flip(halfFloats, width * CHANNELS);
            this.writePng(this.picture(halfFloats, width, height), file);
        } catch (IOException e) {
            Sunflower.LOGGER.warn("An HDR photo couldn't be saved", e);
            this.deleteUnfinished(file);
            return Component.translatable("screenshot.failure", e.getMessage());
        }

        Component link = Component.literal(file.getFileName().toString())
                .withStyle(ChatFormatting.UNDERLINE)
                .withStyle(style -> style.withClickEvent(new ClickEvent.OpenFile(file.toAbsolutePath())));
        return Component.translatable("screenshot.success", link);
    }

    private void deleteUnfinished(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            Sunflower.LOGGER.warn("What there is of the photo {} can't be deleted", file, e);
        }
    }

    /** From half floats between 0 and 1. In place, as large photos take hundreds of megabytes. */
    private void encode(short[] samples) {
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (short) Math.round(Math.clamp(Float.float16ToFloat(samples[i]), 0, 1) * MAX_SAMPLE);
        }
    }

    /** Vanilla's main target starts with the bottom row, and files with the top one. */
    private void flip(short[] samples, int rowLength) {
        short[] top = new short[rowLength];
        for (int low = 0, high = samples.length - rowLength; low < high; low += rowLength, high -= rowLength) {
            System.arraycopy(samples, low, top, 0, rowLength);
            System.arraycopy(samples, high, samples, low, rowLength);
            System.arraycopy(top, 0, samples, high, rowLength);
        }
    }

    /** Leaves out the alpha of the samples. */
    private BufferedImage picture(short[] samples, int width, int height) {
        // Java has no color space for this. It writes the numbers as they are, and the chunk says what they mean.
        ColorModel model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB), false, false,
                Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        WritableRaster raster = Raster.createInterleavedRaster(new DataBufferUShort(samples, samples.length),
                width, height, width * CHANNELS, CHANNELS, new int[]{0, 1, 2}, null);
        return new BufferedImage(model, raster, false, null);
    }

    private void writePng(BufferedImage picture, Path file) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("png").next();
        IIOMetadata metadata =
                writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(picture), null);
        IIOMetadataNode chunk = new IIOMetadataNode("UnknownChunk");
        chunk.setAttribute("type", "cICP");
        chunk.setUserObject(HDR10);
        IIOMetadataNode chunks = new IIOMetadataNode("UnknownChunks");
        chunks.appendChild(chunk);
        IIOMetadataNode root = new IIOMetadataNode(PNG_METADATA);
        root.appendChild(chunks);
        metadata.mergeTree(PNG_METADATA, root);

        Files.createDirectories(file.getParent());
        try (OutputStream opened = Files.newOutputStream(file);
             ImageOutputStream out = new MemoryCacheImageOutputStream(opened)) {
            writer.setOutput(out);
            writer.write(new IIOImage(picture, null, metadata));
        } finally {
            writer.dispose();
        }
    }
}
