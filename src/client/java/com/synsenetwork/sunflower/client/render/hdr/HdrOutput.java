package com.synsenetwork.sunflower.client.render.hdr;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.post.PictureLook;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.GraphicsPipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

/**
 * Maps the exposed HDR picture to the display after the frame warp. Vanilla always gets an 8-bit picture for its
 * overlays, hands and HUD, which {@link #show} draws into its main target together with reverse-Z depth. An SDR frame
 * is mapped in that draw. HDR output, the brightness view and a selection outline that samples the world need the
 * mapped picture as an image of its own first, the backdrop. For HDR output, {@link #backdrop} also keeps the mapped
 * FP16 picture until {@link #present} can restore the share left under the overlays using their alpha.
 * The brightness view maps to a heatmap on either display. Render thread only.
 */
public final class HdrOutput implements AutoCloseable {
    /** Sharpening strength from Complementary Shaders. Without TAA it brings out jagged edges. */
    private static final float SHARPENING_AFTER_TAA = 5;
    private static final float SHARPENING = 2.5f;
    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
    /** {@code OutputSettings} in {@code display_mapping.slang}. */
    private static final int BACKDROP_CONSTANT_BYTES = 11 * Integer.BYTES;
    /** OutputSettings, display and picture sizes and whether the color is ready, in picture_pass.slang. */
    private static final int PICTURE_BYTES = BACKDROP_CONSTANT_BYTES + 5 * Integer.BYTES;
    private static final int TRIANGLE_VERTICES = 3;
    /** {@code Display} in {@code hdr_present_pass.slang}. */
    private static final int DISPLAY_CONSTANT_BYTES = 4 * Integer.BYTES;

    public final HdrDisplay display;
    private final SunflowerVulkanContext ctx;
    private final ComputePipeline backdropPass;
    private final GraphicsPipeline picturePass;
    /** This frame's {@code OutputSettings}, which {@link #backdrop} writes and {@link #show} passes on too. */
    private final int[] constants = new int[BACKDROP_CONSTANT_BYTES / Integer.BYTES];
    private final ComputePipeline presentPass;

    /**
     * The picture before overlays, kept for an outline, the brightness view or HDR. Once made, it stays, as the
     * outline comes and goes with the block under the crosshair.
     */
    private final ImageSlot backdrop;
    /** Whether this frame maps the picture into {@link #backdrop} first, rather than in the draw of {@link #show}. */
    private boolean keepsBackdrop;
    /** What the swapchain gets. Empty unless the display is HDR. */
    private final ImageSlot presented;
    /** This frame's FP16 picture and the main target that got its backdrop. {@code null} if it got something else. */
    private @Nullable SunflowerImage picture;
    private long pictureTarget;
    private boolean showsBrightness;
    private float sharpening;
    private int ditherFrame;
    /** Whether {@link #presented} holds this frame, which frame generation asks for before vanilla's blit does. */
    private boolean hasPresented;
    /** The world border warning for this frame. Its ARGB tint is 0 outside the warning range. */
    private long vignetteView;
    private int vignetteTint;

    public HdrOutput(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.display = new HdrDisplay(ctx);
        this.backdrop = new ImageSlot(ctx, "SDR backdrop", VK12.VK_FORMAT_R8G8B8A8_UNORM);
        this.presented = new ImageSlot(ctx, "HDR presentation", PICTURE_FORMAT, VK12.VK_IMAGE_USAGE_STORAGE_BIT
                | VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);

        this.backdropPass = ComputePipeline.standalone(ctx, "post/post_final_pass", BACKDROP_CONSTANT_BYTES,
                Binding.SAMPLED, Binding.OUTPUT, Binding.OUTPUT, Binding.SAMPLED);
        this.picturePass = new GraphicsPipeline(ctx, "post/picture_pass", GraphicsPipeline.Output.PICTURE,
                PICTURE_BYTES, Binding.IMAGE, Binding.SAMPLED);
        this.presentPass = ComputePipeline.standalone(ctx, "post/hdr_present_pass", DISPLAY_CONSTANT_BYTES,
                Binding.IMAGE, Binding.IMAGE, Binding.IMAGE, Binding.OUTPUT);
    }

    /** Whether the frame that is being put together takes vanilla's vignette through {@link #vignette}. */
    public boolean drawsVignette() {
        DebugView view = SunflowerConfig.HANDLER.instance().debugView;
        return view == DebugView.HDR_BRIGHTNESS || view == DebugView.NONE && this.display.isHdr();
    }

    /** Only for the frame whose HUD vanilla is putting together, as a resource pack may replace the texture. */
    public void vignette(Identifier texture, int tint) {
        AbstractTexture mask = Minecraft.getInstance().getTextureManager().getTexture(texture);
        this.vignetteView = ((VulkanGpuTextureView) mask.getTextureView()).vkImageView();
        this.vignetteTint = tint;
    }

    /** Outside of the frame's commands, as a new image needs its own. Buffer views are ready for vanilla as is. */
    public void beginFrame(int width, int height, DebugView view, boolean upscaled, boolean needsOutline) {
        this.picture = null;
        this.showsBrightness = view == DebugView.HDR_BRIGHTNESS;
        this.sharpening = SunflowerConfig.HANDLER.instance().taa && !upscaled ? SHARPENING_AFTER_TAA : SHARPENING;
        this.keepsBackdrop = view.bufferView() == DebugView.NONE
                && (needsOutline || this.display.isHdr() || this.showsBrightness);
        if (this.keepsBackdrop) {
            this.backdrop.fit(width, height);
        } else {
            this.vignetteTint = 0;
        }
    }

    /**
     * Orders itself after the passes that wrote the picture. The caller has to order what it does with the result.
     *
     * @param picture    exposed HDR or an 8-bit buffer view
     * @param look       how to grade it, apart from the exposure
     * @param scale      {@code FrameView.pictureScale}
     * @param scratch    FP16 at least as large as the main target, available until presentation
     * @param mainTarget vanilla color image that will hold the picture
     * @return the image for {@link #show}, already graded if an outline or the HDR compositor needs a copy
     */
    public SunflowerImage backdrop(VkCommandBuffer cb, SunflowerImage picture, PictureLook look,
                                   int scale, SunflowerImage scratch, long mainTarget) {
        int vignetteTint = this.vignetteTint;
        this.vignetteTint = 0;
        // The depth of an 8-bit view is found with it too.
        this.constants[10] = scale;
        if (picture.format != PICTURE_FORMAT) {
            return picture;
        }

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        float headroom = this.showsBrightness || this.display.isHdr() ? this.display.headroom() : 0;
        // OutputSettings in display_mapping.slang.
        this.constants[0] = Float.floatToIntBits(headroom);
        this.constants[1] = this.showsBrightness ? 1 : 0;
        this.constants[2] = vignetteTint;
        this.constants[3] = this.ditherFrame++;
        this.constants[4] = Float.floatToIntBits(look.saturation());
        this.constants[5] = Float.floatToIntBits(config.hueKeeping);
        this.constants[6] = Float.floatToIntBits(config.sharpening ? this.sharpening : 0);
        this.constants[7] = Float.floatToIntBits(look.vignette());
        this.constants[8] = Float.floatToIntBits(look.contrast());
        this.constants[9] = Float.floatToIntBits(look.warmth());
        if (!this.keepsBackdrop) {
            return picture;
        }

        this.picture = this.display.isHdr() && !this.showsBrightness ? scratch : null;
        this.pictureTarget = mainTarget;
        this.ctx.barriers.computeToCompute(cb);
        SunflowerImage backdrop = this.backdrop.get();
        PassDescriptors descriptors = this.backdropPass.descriptors;
        descriptors.image(0, picture);
        descriptors.image(1, backdrop);
        descriptors.image(2, scratch);
        descriptors.image(3, vignetteTint == 0 ? picture.view : this.vignetteView);

        this.backdropPass.dispatch(cb, backdrop.width, backdrop.height, this.constants);
        return backdrop;
    }

    /** Maps SDR directly into the main attachment. A backdrop or debug buffer is already display ready. */
    public void show(VkCommandBuffer cb, TracedPicture picture, SunflowerImage source, long color, long depth,
                     int width, int height) {
        this.draw(cb, picture, source, this.constants, color, depth, width, height);
        this.ctx.profiler.mark(cb, Section.POST, "display mapping");
    }

    /**
     * Draws the picture of the last {@link #show} once more, as an SDR display gets it on any display and with all of
     * its pixels, for a file.
     */
    public void showForFile(VkCommandBuffer cb, TracedPicture picture, long color, long depth, int width, int height) {
        int[] settings = this.constants.clone();
        // The headroom, whether this is the brightness view, and the scale.
        settings[0] = 0;
        settings[1] = 0;
        settings[10] = 1;
        this.draw(cb, picture, picture.color(), settings, color, depth, width, height);
    }

    /** Whether a picture has highlights to show, unlike the view of a buffer. */
    public boolean isHdr(TracedPicture picture) {
        return picture.color().format == PICTURE_FORMAT;
    }

    /**
     * Writes the picture of the last {@link #show} once more, as an HDR10 display gets it on any display and with all
     * of its pixels, for a file. All images are as large as that.
     *
     * @param backdrop RGBA8, only needed in between
     * @param graded   FP16, only needed in between
     * @param encoded  FP16, gets Rec. 2020 colors with the PQ curve
     */
    public void encodeForFile(VkCommandBuffer cb, TracedPicture picture, SunflowerImage backdrop,
                              SunflowerImage graded, SunflowerImage encoded) {
        int[] settings = this.constants.clone();
        // The headroom, whether this is the brightness view, the world border's tint, and the scale.
        settings[0] = Float.floatToIntBits(this.display.headroom());
        settings[1] = 0;
        settings[2] = 0;
        settings[10] = 1;
        PassDescriptors mapping = this.backdropPass.descriptors;
        mapping.image(0, picture.color());
        mapping.image(1, backdrop);
        mapping.image(2, graded);
        mapping.image(3, picture.color());
        this.ctx.barriers.computeToCompute(cb);
        this.backdropPass.dispatch(cb, backdrop.width, backdrop.height, settings);
        this.ctx.barriers.computeToCompute(cb);
        this.encode(cb, backdrop.view, backdrop.view, graded.view, encoded, true);
    }

    private void draw(VkCommandBuffer cb, TracedPicture picture, SunflowerImage source, int[] outputSettings,
                      long color, long depth, int width, int height) {
        this.picturePass.descriptors.image(0, picture.depth());
        this.picturePass.descriptors.image(1, source);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer settings = stack.malloc(PICTURE_BYTES);
            settings.asIntBuffer().put(outputSettings).put(source.format == PICTURE_FORMAT ? 0 : 1)
                    .put(width).put(height).put(picture.color().width).put(picture.color().height);
            this.picturePass.draw(cb, width, height, color, depth, settings, TRIANGLE_VERTICES, 1);
        }
    }

    /**
     * Writes what vanilla's main target shows as the display takes it. For {@link #present}, and for frame generation,
     * whose picture of the world without hands and HUD has to match the finished one. Only on an HDR display. The
     * caller orders it against everything else.
     *
     * @param target FP16, as large as the main target
     */
    public void encode(VkCommandBuffer cb, long mainTarget, long mainTargetView, SunflowerImage target) {
        SunflowerImage backdrop = this.backdrop.get();
        boolean hasPicture = this.picture != null && mainTarget == this.pictureTarget
                && target.width == backdrop.width && target.height == backdrop.height;

        this.encode(cb, mainTargetView, hasPicture ? backdrop.view : VK12.VK_NULL_HANDLE,
                hasPicture ? this.picture.view : VK12.VK_NULL_HANDLE, target, this.display.isHdr10());
    }

    /**
     * @param shown    what an SDR display would get
     * @param backdrop what is below everything in that, and {@code VK_NULL_HANDLE} without a picture
     * @param picture  the backdrop with its highlights
     */
    private void encode(VkCommandBuffer cb, long shown, long backdrop, long picture, SunflowerImage target,
                        boolean isHdr10) {
        boolean hasPicture = backdrop != VK12.VK_NULL_HANDLE;
        PassDescriptors descriptors = this.presentPass.descriptors;
        descriptors.image(0, shown);
        descriptors.image(1, hasPicture ? backdrop : shown);
        descriptors.image(2, hasPicture ? picture : shown);
        descriptors.image(3, target);
        // Display in hdr_present_pass.slang.
        int[] constants = {Float.floatToIntBits(this.display.paperWhiteNits()),
                Float.floatToIntBits(this.display.peakNits()), hasPicture ? 1 : 0, isHdr10 ? 1 : 0};
        this.presentPass.dispatch(cb, target.width, target.height, constants);
    }

    /**
     * Readies the image for the swapchain, before vanilla records its blit, as a new image needs commands of its own.
     *
     * @param surface vanilla's, to see what it could show
     */
    public void prepare(long surface, int width, int height) {
        this.hasPresented = false;
        this.display.probeOnce(surface);
        if (this.display.isHdr()) {
            this.presented.fit(width, height);
        } else {
            this.presented.release();
        }
    }

    /**
     * Only on an HDR display, after {@link #prepare}. Orders itself after vanilla's draws and before a blit.
     *
     * @return the image to show in place of the main target, which is written once a frame
     */
    public long present(VkCommandBuffer cb, long mainTarget, long mainTargetView) {
        if (!this.hasPresented) {
            this.ctx.barriers.full(cb);
            this.encode(cb, mainTarget, mainTargetView, this.presented.get());
            this.ctx.barriers.computeToBlit(cb);

            this.picture = null;
            this.hasPresented = true;
        }
        return this.presented.get().handle;
    }

    public long imageBytes() {
        return this.backdrop.sizeBytes() + this.presented.sizeBytes();
    }

    public void release() {
        this.vignetteTint = 0;
        this.picture = null;
        this.backdrop.release();
        this.presented.release();
    }

    @Override
    public void close() {
        this.display.close();
        this.release();
        this.picturePass.close();
        this.backdropPass.close();
        this.presentPass.close();
    }
}
