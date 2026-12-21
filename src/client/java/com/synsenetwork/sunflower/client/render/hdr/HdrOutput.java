package com.synsenetwork.sunflower.client.render.hdr;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.warp.TracedPicture;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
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
    /** Complementary's default compensates for TAA. Without TAA the same strength brings out jagged edges. */
    private static final float SHARPENING_AFTER_TAA = 5;
    private static final float SHARPENING = 2.5f;
    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
    /** {@code OutputSettings} in {@code display_mapping.slang}. */
    private static final int BACKDROP_CONSTANT_BYTES = 8 * Integer.BYTES;
    /** OutputSettings, display and picture sizes and whether the color is ready, in picture_pass.slang. */
    private static final int PICTURE_BYTES = BACKDROP_CONSTANT_BYTES + 5 * Integer.BYTES;
    private static final int TRIANGLE_VERTICES = 3;
    /** {@code Display} in {@code hdr_present_pass.slang}. */
    private static final int DISPLAY_CONSTANT_BYTES = 4 * Integer.BYTES;

    public final HdrDisplay display;
    private final SunflowerVulkanContext ctx;
    private final long sampler;
    private final ComputePipeline backdropPass;
    private final GraphicsPipeline picturePass;
    /** This frame's {@code OutputSettings}, which {@link #backdrop} writes and {@link #show} passes on too. */
    private final int[] constants = new int[BACKDROP_CONSTANT_BYTES / Integer.BYTES];
    private final ComputePipeline presentPass;

    /** The picture before overlays, kept for an outline, the brightness view or HDR. */
    private @Nullable SunflowerImage backdrop;
    /** What the swapchain gets. {@code null} unless the display is HDR. */
    private @Nullable SunflowerImage presented;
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
        this.sampler =
                ((VulkanGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)).vkSampler();

        DescriptorSets.Binding sampled = Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
        DescriptorSets.Binding storage = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
        DescriptorSets.Binding combined = Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        this.backdropPass = ComputePipeline.standalone(ctx, "post/post_final_pass", BACKDROP_CONSTANT_BYTES,
                combined, storage, storage, combined);
        this.picturePass = new GraphicsPipeline(ctx, "post/picture_pass", GraphicsPipeline.Output.PICTURE,
                PICTURE_BYTES, sampled, combined);
        this.presentPass = ComputePipeline.standalone(ctx, "post/hdr_present_pass", DISPLAY_CONSTANT_BYTES,
                sampled, sampled, sampled, storage);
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
        boolean keepsBackdrop = view.bufferView() == DebugView.NONE
                && (needsOutline || this.display.isHdr() || this.showsBrightness);
        if (this.backdrop != null
                && (!keepsBackdrop || this.backdrop.width != width || this.backdrop.height != height)) {
            this.backdrop.close();
            this.backdrop = null;
        }
        if (!keepsBackdrop) {
            this.vignetteTint = 0;
        } else if (this.backdrop == null) {
            this.backdrop = new SunflowerImage(this.ctx, "SDR backdrop", VK12.VK_FORMAT_R8G8B8A8_UNORM,
                    width, height, USAGE);
        }
    }

    /**
     * Orders itself after the passes that wrote the picture. The caller has to order what it does with the result.
     *
     * @param picture    exposed HDR or an 8-bit buffer view
     * @param scratch    FP16 at least as large as the main target, available until presentation
     * @param mainTarget vanilla color image that will hold the picture
     * @return the image for {@link #show}, already graded if an outline or the HDR compositor needs a copy
     */
    public SunflowerImage backdrop(VkCommandBuffer cb, SunflowerImage picture, SunflowerImage scratch,
                                   long mainTarget) {
        int vignetteTint = this.vignetteTint;
        this.vignetteTint = 0;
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
        this.constants[4] = Float.floatToIntBits(config.saturation);
        this.constants[5] = Float.floatToIntBits(config.hueKeeping);
        this.constants[6] = Float.floatToIntBits(config.sharpening ? this.sharpening : 0);
        this.constants[7] = config.vignette ? 1 : 0;
        if (this.backdrop == null) {
            return picture;
        }

        this.picture = this.display.isHdr() && !this.showsBrightness ? scratch : null;
        this.pictureTarget = mainTarget;
        this.ctx.barriers.computeToCompute(cb);
        PassDescriptors descriptors = this.backdropPass.descriptors;
        descriptors.image(0, picture.view, this.sampler);
        descriptors.image(1, this.backdrop.view, 0);
        descriptors.image(2, scratch.view, 0);
        descriptors.image(3, vignetteTint == 0 ? picture.view : this.vignetteView, this.sampler);

        this.backdropPass.dispatch(cb, this.backdrop.width, this.backdrop.height, this.constants);
        return this.backdrop;
    }

    /** Maps SDR directly into the main attachment. A backdrop or debug buffer is already display ready. */
    public void show(VkCommandBuffer cb, TracedPicture picture, SunflowerImage source, long color, long depth,
                     int width, int height) {
        this.picturePass.descriptors.image(0, picture.depth().view, 0);
        this.picturePass.descriptors.image(1, source.view, this.sampler);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer settings = stack.malloc(PICTURE_BYTES);
            settings.asIntBuffer().put(this.constants).put(width).put(height)
                    .put(picture.color().width).put(picture.color().height)
                    .put(source.format == PICTURE_FORMAT ? 0 : 1);
            this.picturePass.draw(cb, width, height, color, depth, settings, TRIANGLE_VERTICES, 1);
        }
        this.ctx.profiler.mark(cb, Section.POST, "display mapping");
    }

    /**
     * Writes what vanilla's main target shows as the display takes it. For {@link #present}, and for frame generation,
     * whose picture of the world without hands and HUD has to match the finished one. Only on an HDR display. The
     * caller orders it against everything else.
     *
     * @param target FP16, as large as the main target
     */
    public void encode(VkCommandBuffer cb, long mainTarget, long mainTargetView, SunflowerImage target) {
        boolean hasPicture = this.picture != null && mainTarget == this.pictureTarget
                && target.width == this.backdrop.width && target.height == this.backdrop.height;

        PassDescriptors descriptors = this.presentPass.descriptors;
        descriptors.image(0, mainTargetView, 0);
        descriptors.image(1, hasPicture ? this.backdrop.view : mainTargetView, 0);
        descriptors.image(2, hasPicture ? this.picture.view : mainTargetView, 0);
        descriptors.image(3, target.view, 0);
        // Display in hdr_present_pass.slang.
        int[] constants = {Float.floatToIntBits(this.display.paperWhiteNits()),
                Float.floatToIntBits(this.display.peakNits()), hasPicture ? 1 : 0, this.display.isHdr10() ? 1 : 0};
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
        if (!this.display.isHdr()) {
            this.releasePresented();
            return;
        }
        if (this.presented != null && this.presented.width == width && this.presented.height == height) {
            return;
        }

        this.releasePresented();
        this.presented = new SunflowerImage(this.ctx, "HDR presentation", PICTURE_FORMAT,
                width, height, USAGE | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
    }

    /**
     * Only on an HDR display, after {@link #prepare}. Orders itself after vanilla's draws and before a blit.
     *
     * @return the image to show in place of the main target, which is written once a frame
     */
    public long present(VkCommandBuffer cb, long mainTarget, long mainTargetView) {
        if (!this.hasPresented) {
            this.encodePresentation(cb, mainTarget, mainTargetView);
            this.ctx.barriers.computeToBlit(cb);
        }
        return this.presented.handle;
    }

    /** Before the first blit. The caller's vendor barrier orders the encoding before both generation and blit. */
    public long presentForGeneration(VkCommandBuffer cb, long mainTarget, long mainTargetView) {
        this.encodePresentation(cb, mainTarget, mainTargetView);
        return this.presented.handle;
    }

    private void encodePresentation(VkCommandBuffer cb, long mainTarget, long mainTargetView) {
        this.ctx.barriers.full(cb);
        this.encode(cb, mainTarget, mainTargetView, this.presented);
        this.picture = null;
        this.hasPresented = true;
    }

    public long imageBytes() {
        return (this.backdrop == null ? 0 : this.backdrop.sizeBytes)
                + (this.presented == null ? 0 : this.presented.sizeBytes);
    }

    public void release() {
        this.vignetteTint = 0;
        this.picture = null;
        if (this.backdrop != null) {
            this.backdrop.close();
            this.backdrop = null;
        }
        this.releasePresented();
    }

    private void releasePresented() {
        if (this.presented != null) {
            this.presented.close();
            this.presented = null;
        }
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
