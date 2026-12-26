package com.synsenetwork.sunflower.gametest;

import com.synsenetwork.sunflower.client.config.FrameGeneratorKind;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Every frame generator that this machine runs. While the camera moves, the pictures that it puts between two frames
 * have to be the ones that are traced there.
 */
final class FrameGenerationScenes extends SceneGroup {
    private static final Logger LOGGER = LoggerFactory.getLogger("sunflower-gametest");
    private static final int FRAMES = 20;
    /** Eight pixels of the picture, so that half of it tells a generated picture from either frame. */
    private static final double BLOCKS_PER_FRAME = 0.2;
    private static final int BLOCK_PIXELS = 4;
    /** How much closer a generated picture has to be to the traced one than the frame after it is. */
    private static final double MIN_IMPROVEMENT = 4;
    private static final int PIXEL_BYTES = 4;
    /** Vanilla has submitted the copy by then, and waited for the frame that it belongs to. */
    private static final int READBACK_TICKS = 4;

    FrameGenerationScenes(ClientGameTestContext context, TestSingleplayerContext world) {
        super(context, world);
    }

    void movingCamera() {
        this.buildDetailedWall();
        this.run("gamemode spectator @a");
        this.toggleHud();
        this.configure(config -> {
            config.eyeAdaptation = false;
            config.frameWarp = false;
            config.limitGeneratedFrames = false;
        });

        BufferedImage halfway = this.pictureAt("generated_truth", FRAMES - 0.5);
        BufferedImage frame = this.pictureAt("generated_next_frame", FRAMES);
        double frameError = this.difference(frame, halfway, BLOCK_PIXELS).absolute();
        LOGGER.info("A traced frame is {} of 255 off the picture halfway to the one before", frameError);
        for (FrameGeneratorKind kind : FrameGeneratorKind.values()) {
            String reason = this.context.computeOnClient(client ->
                    SunflowerRenderer.instance().frameGenerator().whyNot(kind));
            if (reason != null) {
                LOGGER.info("{} doesn't run here: {}", kind, reason);
                continue;
            }

            BufferedImage picture = this.generate(kind, SunflowerConfig.MIN_FRAME_MULTIPLIER);
            double error = this.difference(picture, halfway, BLOCK_PIXELS).absolute();
            LOGGER.info("{}: the generated picture is {} of 255 off the traced one", kind, error);
            if (error * MIN_IMPROVEMENT > frameError) {
                throw new AssertionError(kind + " doesn't put its picture halfway between two frames");
            }

            // The GPU may be able to make more than the settings offer.
            int most = Math.min(SunflowerConfig.MAX_FRAME_MULTIPLIER, this.context.computeOnClient(client ->
                    SunflowerRenderer.instance().frameGenerator().maxPictures(kind)) + 1);
            for (int multiplier = SunflowerConfig.MIN_FRAME_MULTIPLIER + 1; multiplier <= most; multiplier++) {
                this.checkLastPicture(kind, multiplier, halfway, frame);
            }
        }

        SunflowerConfig defaults = new SunflowerConfig();
        this.configure(config -> {
            config.eyeAdaptation = defaults.eyeAdaptation;
            config.frameWarp = defaults.frameWarp;
            config.limitGeneratedFrames = defaults.limitGeneratedFrames;
            config.frameGenerator = defaults.frameGenerator;
            config.frameMultiplier = defaults.frameMultiplier;
            config.frameGeneration = defaults.frameGeneration;
        });
        this.toggleHud();
        this.run("gamemode creative @a");
    }

    private BufferedImage pictureAt(String name, double frame) {
        this.goTo(MORNING, WALL_VIEW.formatted(WALL_Z + frame * BLOCKS_PER_FRAME));
        return this.picture(name);
    }

    /** Of several pictures between two frames, the last lies closer to the second frame than halfway. */
    private void checkLastPicture(FrameGeneratorKind kind, int multiplier, BufferedImage halfway,
                                  BufferedImage frame) {
        BufferedImage traced = this.pictureAt("generated_truth_" + multiplier + "x", FRAMES - 1.0 / multiplier);
        BufferedImage picture = this.generate(kind, multiplier);
        double error = this.difference(picture, traced, BLOCK_PIXELS).absolute();
        double halfwayError = this.difference(picture, halfway, BLOCK_PIXELS).absolute();
        double frameError = this.difference(picture, frame, BLOCK_PIXELS).absolute();

        LOGGER.info("{} at {}x: the last picture is {} of 255 off the traced one, {} off halfway, {} off the frame",
                kind, multiplier, error, halfwayError, frameError);
        if (error >= Math.min(halfwayError, frameError)) {
            throw new AssertionError(kind + " puts the last picture of " + multiplier + "x in the wrong place");
        }
    }

    /** The last picture before the last of {@link #FRAMES}. */
    private BufferedImage generate(FrameGeneratorKind kind, int multiplier) {
        this.configure(config -> {
            config.frameGenerator = kind;
            config.frameMultiplier = multiplier;
            config.frameGeneration = true;
        });
        this.goTo(MORNING, WALL_VIEW.formatted(WALL_Z));
        this.settle();
        this.framesAlongWall(FRAMES, BLOCKS_PER_FRAME);

        SunflowerVulkanContext ctx = SunflowerRenderer.instance().context();
        SunflowerImage image = this.context.computeOnClient(client ->
                SunflowerRenderer.instance().frameGenerator().generatedPicture());
        if (image == null) {
            throw new AssertionError(kind + " could be loaded but generates nothing: "
                    + this.context.computeOnClient(client ->
                    SunflowerRenderer.instance().framePresenter().presentationIssue()));
        }
        SunflowerBuffer buffer = this.context.computeOnClient(client -> SunflowerBuffer.hostReadable(ctx,
                "generated frame of a test", (long) image.width * image.height * PIXEL_BYTES,
                VK14.VK_BUFFER_USAGE_TRANSFER_DST_BIT));
        this.context.runOnClient(client -> ctx.runTransient(cb -> this.copy(ctx, cb, image, buffer)));
        this.context.waitTicks(READBACK_TICKS);

        BufferedImage picture = this.context.computeOnClient(client ->
                this.read(buffer.mapped(), image.width, image.height));
        this.context.runOnClient(client -> buffer.close());
        this.save(picture, "generated_" + kind.name().toLowerCase(Locale.ROOT) + "_" + multiplier + "x");
        return picture;
    }

    private void copy(SunflowerVulkanContext ctx, VkCommandBuffer cb, SunflowerImage image, SunflowerBuffer buffer) {
        ctx.barriers.full(cb);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.imageSubresource().aspectMask(VK14.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.imageExtent().set(image.width, image.height, 1);
            VK14.vkCmdCopyImageToBuffer(cb, image.handle, VK14.VK_IMAGE_LAYOUT_GENERAL, buffer.handle, region);
        }
    }

    /** Row 0 is the lowest of the screen. */
    private BufferedImage read(ByteBuffer pixels, int width, int height) {
        BufferedImage picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int offset = ((height - 1 - y) * width + x) * PIXEL_BYTES;
                int red = pixels.get(offset) & 0xFF;
                int green = pixels.get(offset + 1) & 0xFF;
                int blue = pixels.get(offset + 2) & 0xFF;
                picture.setRGB(x, y, red << 16 | green << 8 | blue);
            }
        }
        return picture;
    }

    private void save(BufferedImage picture, String name) {
        try {
            ImageIO.write(picture, "png", SCREENSHOTS.resolve(name + ".png").toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
