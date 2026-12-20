package com.synsenetwork.sunflower.client.render.hdr;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets;
import com.synsenetwork.sunflower.client.vulkan.pipeline.PassDescriptors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Maps the exposed HDR picture to the display after the frame warp. Vanilla always gets an 8-bit backdrop for
 * its overlays, hands and HUD. For HDR output, {@link #backdrop} also keeps the mapped FP16 picture until
 * {@link #present} can restore it wherever vanilla left the backdrop untouched. The brightness view maps to a
 * heatmap on either display. Render thread only.
 */
public final class HdrOutput implements AutoCloseable {
    /** Complementary's default compensates for TAA. Without TAA the same strength brings out jagged edges. */
    private static final float SHARPENING_AFTER_TAA = 5;
    private static final float SHARPENING = 2.5f;
    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT
            | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    /** {@code OutputSettings} in {@code post_final_pass.slang}. */
    private static final int BACKDROP_CONSTANT_BYTES = 8 * Integer.BYTES;
    /** {@code Display} in {@code hdr_present_pass.slang}. */
    private static final int DISPLAY_CONSTANT_BYTES = 4 * Integer.BYTES;

    public final HdrDisplay display;
    private final SunflowerVulkanContext ctx;
    private final long sampler;
    private final ComputePipeline backdropPass;
    private final ComputePipeline presentPass;

    /** What vanilla's main target gets as the picture. {@code null} until the first picture. */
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
    public void beginFrame(int width, int height, DebugView view, boolean upscaled) {
        this.picture = null;
        this.showsBrightness = view == DebugView.HDR_BRIGHTNESS;
        if (view.bufferView() != DebugView.NONE) {
            return;
        }

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        this.sharpening = config.taa && !upscaled ? SHARPENING_AFTER_TAA : SHARPENING;
        if (this.backdrop == null || this.backdrop.width != width || this.backdrop.height != height) {
            if (this.backdrop != null) {
                this.backdrop.close();
            }
            this.backdrop = new SunflowerImage(this.ctx, "SDR backdrop", VK12.VK_FORMAT_R8G8B8A8_UNORM,
                    width, height, USAGE);
        }
    }

    /**
     * Orders itself after the passes that wrote the picture. The caller has to order what it does with the result.
     *
     * @param picture    exposed HDR or an 8-bit buffer view
     * @param scratch    FP16 at least as large as the main target, available until presentation
     * @param mainTarget vanilla's, which the result is about to be copied to
     */
    public SunflowerImage backdrop(VkCommandBuffer cb, SunflowerImage picture, SunflowerImage scratch,
                                   long mainTarget) {
        if (picture.format != PICTURE_FORMAT) {
            return picture;
        }

        this.picture = this.display.isHdr() && !this.showsBrightness ? scratch : null;
        this.pictureTarget = mainTarget;
        this.ctx.barriers.computeToCompute(cb);
        PassDescriptors descriptors = this.backdropPass.descriptors;
        descriptors.image(0, picture.view, this.sampler);
        descriptors.image(1, this.backdrop.view, 0);
        descriptors.image(2, scratch.view, 0);
        descriptors.image(3, this.vignetteTint == 0 ? picture.view : this.vignetteView, this.sampler);

        // OutputSettings in post_final_pass.slang.
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        float headroom = this.showsBrightness || this.display.isHdr() ? this.display.headroom() : 0;
        int[] constants = {Float.floatToIntBits(headroom), this.showsBrightness ? 1 : 0,
                this.vignetteTint, this.ditherFrame++, Float.floatToIntBits(config.saturation),
                Float.floatToIntBits(config.hueKeeping), Float.floatToIntBits(config.sharpening ? this.sharpening : 0),
                config.vignette ? 1 : 0};
        this.backdropPass.dispatch(cb, this.backdrop.width, this.backdrop.height, constants);
        this.ctx.profiler.mark(cb, Section.POST, "display mapping");
        this.vignetteTint = 0;
        return this.backdrop;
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
        this.presented = new SunflowerImage(this.ctx, "HDR presentation", PICTURE_FORMAT, width, height, USAGE);
    }

    /**
     * Only on an HDR display, after {@link #prepare}. Orders itself after vanilla's draws and before a blit.
     *
     * @return the image to show in place of the main target, which is written once a frame
     */
    public long present(VkCommandBuffer cb, long mainTarget, long mainTargetView) {
        if (!this.hasPresented) {
            this.ctx.barriers.full(cb);
            this.encode(cb, mainTarget, mainTargetView, this.presented);
            this.ctx.barriers.computeToBlit(cb);

            this.picture = null;
            this.hasPresented = true;
        }
        return this.presented.handle;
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
        this.backdropPass.close();
        this.presentPass.close();
    }
}
