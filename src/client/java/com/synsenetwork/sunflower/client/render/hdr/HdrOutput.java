package com.synsenetwork.sunflower.client.render.hdr;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Brings the picture to an HDR display past vanilla's main target, which has 8 bits and which vanilla still draws its
 * overlays, the hands' layer and the HUD on:
 *
 * <ol>
 * <li>{@link #beginFrame} has post-processing keep the picture in FP16, as sRGB that goes on beyond 1, which is paper
 * white.</li>
 * <li>{@link #backdrop} makes the picture that goes to the main target in its place, where nothing is brighter than
 * paper white.</li>
 * <li>{@link #present} gives vanilla's blit to the swapchain an image to read instead of the main target: the FP16
 * picture wherever the main target still shows the backdrop, and whatever vanilla drew elsewhere at paper white, both
 * as the display takes them.</li>
 * </ol>
 *
 * <p>Vanilla's vignette would change every pixel of the backdrop, so {@code HudMixin} sends it here and both passes
 * lay it over the picture themselves. The debug view {@link DebugView#HDR_BRIGHTNESS} uses the first two steps on any
 * display, with a backdrop that shows how bright each pixel is. Render thread only.
 */
public final class HdrOutput implements AutoCloseable {
    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT
            | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    /** {@code Backdrop} in {@code hdr_backdrop_pass.slang}. */
    private static final int BACKDROP_CONSTANT_BYTES = 3 * Integer.BYTES;
    /** {@code Display} in {@code hdr_present_pass.slang}. */
    private static final int DISPLAY_CONSTANT_BYTES = 5 * Integer.BYTES;

    public final HdrDisplay display;
    private final SunflowerVulkanContext ctx;
    private final long vignetteSampler;
    private final ComputePipeline backdropPass;
    private final ComputePipeline presentPass;

    /** What vanilla's main target gets as the picture. {@code null} while the picture itself is SDR. */
    private @Nullable SunflowerImage backdrop;
    /** What the swapchain gets. {@code null} unless the display is HDR. */
    private @Nullable SunflowerImage presented;
    /** This frame's FP16 picture and the main target that got its backdrop. {@code null} if it got something else. */
    private @Nullable SunflowerImage picture;
    private long pictureTarget;
    private boolean showsBrightness;
    /** Whether {@link #presented} holds this frame, which frame generation asks for before vanilla's blit does. */
    private boolean hasPresented;
    /** Vanilla's vignette of this frame: its texture and ARGB tint, which is 0 if it draws none. */
    private long vignetteView;
    private int vignetteTint;

    public HdrOutput(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.display = new HdrDisplay(ctx);
        this.vignetteSampler =
                ((VulkanGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)).vkSampler();

        var sampled = Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
        var storage = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
        var vignette = Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        this.backdropPass = ComputePipeline.standalone(ctx, "post/hdr_backdrop_pass", BACKDROP_CONSTANT_BYTES,
                sampled, storage, vignette);
        this.presentPass = ComputePipeline.standalone(ctx, "post/hdr_present_pass", DISPLAY_CONSTANT_BYTES,
                sampled, sampled, sampled, storage, vignette);
    }

    /** Whether the frame that is being put together takes vanilla's vignette through {@link #vignette}. */
    public boolean drawsVignette() {
        DebugView view = SunflowerConfig.HANDLER.instance().debugView;
        return view == DebugView.HDR_BRIGHTNESS || view == DebugView.NONE && this.display.isHdr();
    }

    /** Only for the frame whose HUD vanilla is putting together, as a resource pack may replace the texture. */
    public void vignette(Identifier texture, int tint) {
        var mask = Minecraft.getInstance().getTextureManager().getTexture(texture);
        this.vignetteView = ((VulkanGpuTextureView) mask.getTextureView()).vkImageView();
        this.vignetteTint = tint;
    }

    /**
     * Readies the backdrop for a frame of the world. Outside of the frame's commands, as a new image needs its own.
     *
     * @return what post-processing has to map the picture to: how many times paper white it may get, or 0 for SDR
     */
    public float beginFrame(int width, int height, DebugView view) {
        this.picture = null;
        this.showsBrightness = view == DebugView.HDR_BRIGHTNESS;
        if (!this.showsBrightness && !this.display.isHdr()) {
            this.release();
            return 0;
        }
        // A buffer view is no picture of the world, and goes to the display like the HUD.
        if (view.bufferView() != DebugView.NONE) {
            return 0;
        }

        if (this.backdrop == null || this.backdrop.width != width || this.backdrop.height != height) {
            if (this.backdrop != null) {
                this.backdrop.close();
            }
            this.backdrop = new SunflowerImage(this.ctx, "SDR backdrop", VK12.VK_FORMAT_R8G8B8A8_UNORM,
                    width, height, USAGE);
        }
        return this.display.headroom();
    }

    /**
     * Orders itself after the passes that wrote the picture. The caller has to order what it does with the result.
     *
     * @param picture    the finished picture, at least as large as the main target and with the same center
     * @param mainTarget vanilla's, which the result is about to be copied to
     * @return what to copy there: the picture itself if it is SDR
     */
    public SunflowerImage backdrop(VkCommandBuffer cb, SunflowerImage picture, long mainTarget) {
        if (picture.format != PICTURE_FORMAT) {
            return picture;
        }

        // What shows the brightness is no backdrop to put the picture back over.
        this.picture = this.showsBrightness ? null : picture;
        this.pictureTarget = mainTarget;
        this.ctx.barriers.computeToCompute(cb);

        var descriptors = this.backdropPass.descriptors;
        descriptors.image(0, picture.view, 0);
        descriptors.image(1, this.backdrop.view, 0);
        descriptors.image(2, this.vignetteTint == 0 ? picture.view : this.vignetteView, this.vignetteSampler);
        // Backdrop in hdr_backdrop_pass.slang.
        int[] constants = {this.vignetteTint, Float.floatToIntBits(this.display.headroom()),
                this.showsBrightness ? 1 : 0};
        this.backdropPass.dispatch(cb, this.backdrop.width, this.backdrop.height, constants);

        // On an SDR display nothing presents the frame through here, which is where the vignette ends otherwise.
        if (this.showsBrightness) {
            this.vignetteTint = 0;
        }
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

        var descriptors = this.presentPass.descriptors;
        descriptors.image(0, mainTargetView, 0);
        descriptors.image(1, hasPicture ? this.backdrop.view : mainTargetView, 0);
        descriptors.image(2, hasPicture ? this.picture.view : mainTargetView, 0);
        descriptors.image(3, target.view, 0);
        descriptors.image(4, this.vignetteTint == 0 ? mainTargetView : this.vignetteView, this.vignetteSampler);
        // Display in hdr_present_pass.slang.
        int[] constants = {Float.floatToIntBits(this.display.paperWhiteNits()),
                Float.floatToIntBits(this.display.peakNits()), hasPicture ? 1 : 0, this.display.isHdr10() ? 1 : 0,
                this.vignetteTint};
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
            this.vignetteTint = 0;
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
