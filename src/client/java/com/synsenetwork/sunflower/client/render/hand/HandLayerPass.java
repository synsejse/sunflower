package com.synsenetwork.sunflower.client.render.hand;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.post.BloomDownsample;
import com.synsenetwork.sunflower.client.render.post.BloomPyramid;
import com.synsenetwork.sunflower.client.scene.dynamic.HandArea;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.Std140Writer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.vulkan.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding;
import com.synsenetwork.sunflower.client.vulkan.pipeline.GraphicsPipeline;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Draws the player's hands and what they hold as a layer over the finished picture, where vanilla draws its own. The
 * traced picture has all of the world that way, also behind the hands, which the frame warp and generated frames need:
 * both show what a hand has hidden a moment ago.
 *
 * <p>{@link #recordLight} and {@link #resolveLight} gather light at the camera alongside the world's light.
 * {@link #record} draws the hands into a picture of their own and {@link #draw} lays that over
 * vanilla's main target, see {@code hand_overlay_pass.slang}. A light in the hands glows as bloom would make it, which
 * the layer has to do for itself, see {@code hand_glow_pass.slang}. Takes no memory for images until {@link #resize}.
 */
public final class HandLayerPass implements AutoCloseable {
    private static final Binding UNIFORMS = Binding.single(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
    private static final Binding BUFFER = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
    private static final Binding IMAGE = Binding.single(VK12.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE);
    private static final Binding SAMPLED = Binding.single(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
    private static final Binding OUTPUT = Binding.single(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);

    /** The dispatches, in the order they run. Those from {@link #GLOW_SOURCE} on only for hands that glow. */
    private enum Stage {
        /** Gathers the light at the camera. */
        LIGHT("hand/hand_light_pass", BUFFER),
        RESOLVE("hand/hand_light_resolve_pass", UNIFORMS, BUFFER),
        /** Draws the hands in that light, as long as nothing of them lets light through. */
        OPAQUE("hand/hand_opaque_pass", UNIFORMS, BUFFER, BUFFER, OUTPUT, OUTPUT),
        /** Draws them with what they hold of glass and the like, in place of {@link #OPAQUE}. */
        HANDS("hand/hand_pass", UNIFORMS, BUFFER, BUFFER, OUTPUT, OUTPUT),
        /** Halves their light into the first level of a pyramid. */
        GLOW_SOURCE("hand/hand_glow_source_pass", UNIFORMS, IMAGE, OUTPUT),
        /** Blurs the levels and adds them up. */
        GLOW("hand/hand_glow_pass", UNIFORMS, SAMPLED, OUTPUT);

        private final String file;
        private final Binding[] bindings;

        Stage(String file, Binding... bindings) {
            this.file = file;
            this.bindings = bindings;
        }
    }

    /** {@code HandSettings} in {@code hand_settings.slang}. */
    private static final int SETTINGS_BYTES = 64;
    /** {@code EyeLight} in {@code eye_light.slang}. */
    private static final int EYE_LIGHT_BYTES = 304;
    /** The groups in {@code eye_light.slang}, each a square in {@code hand_light_pass.slang}. */
    private static final int LIGHT_GROUPS = 8;
    private static final int LIGHT_THREADS_PER_SIDE = 8;
    /** {@code Layer} in {@code hand_overlay_pass.slang}. */
    private static final int LAYER_BYTES = 32;
    private static final int VERTICES_PER_LAYER = 6;
    /** A glow is soft enough for a quarter of the display's pixels each way. */
    private static final int GLOW_DIVISOR = 4;

    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R8G8B8A8_UNORM;
    private static final int LIGHT_FORMAT = VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;

    private static final double NS_PER_SECOND = 1e9;
    /** For a frame that has no light of one before it to go on from. */
    private static final float NO_PREVIOUS_FRAME = -1;

    /** What {@link #record} leaves for {@link #draw}. */
    private record Hands(HandArea area, boolean glow) {
    }

    private final SunflowerVulkanContext ctx;
    private final long sampler;
    private final BloomDownsample bloom;
    private final SunflowerBuffer[] settings = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    /** Stays on the GPU, which gathers the light and uses it. */
    private final SunflowerBuffer eyeLight;
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    /** Only {@code null} if it has failed to load. */
    private GraphicsPipeline overlay;
    /** As large as the display. All images are {@code null} until the first resize. */
    private SunflowerImage picture;
    /** What vanilla's main target shows where the layer goes, before it does. */
    private SunflowerImage behind;
    /** The hand light in half its size, in a quarter, and so on. */
    private SunflowerImage pyramid;
    private SunflowerImage glow;
    /** This frame's hands, {@code null} once they are drawn or if there are none. */
    private @Nullable Hands hands;
    /** 0 if the last frame had no hands. */
    private long lastLightNs;
    private int drawnFrames;
    private boolean closed;

    /** @throws RuntimeException if a shader fails to load, with everything created before it closed again */
    public HandLayerPass(SunflowerVulkanContext ctx, SceneBindings scene) {
        this.ctx = ctx;
        this.bloom = new BloomDownsample(ctx, scene);
        this.sampler = ctx.createLinearSampler("hands");

        for (int i = 0; i < this.settings.length; i++) {
            this.settings[i] = SunflowerBuffer.hostVisible(
                    ctx, "hand settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
        this.eyeLight = SunflowerBuffer.deviceLocal(
                ctx, "light at the camera", (LIGHT_GROUPS + 1) * EYE_LIGHT_BYTES,
                VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);

        try {
            for (Stage stage : Stage.values()) {
                this.pipelines.put(stage, new ComputePipeline(ctx, stage.file, scene.descriptors, stage.bindings));
            }
            this.overlay = new GraphicsPipeline(ctx, "hand/hand_overlay_pass", GraphicsPipeline.Output.OVERLAY,
                    LAYER_BYTES, IMAGE, IMAGE, SAMPLED);
        } catch (RuntimeException e) {
            this.close();
            throw e;
        }
    }

    /** To the size of the display. Outside of {@link #record}, as new images need commands of their own. */
    public void resize(int width, int height, boolean holdsLight) {
        if (this.picture == null || this.picture.width != width || this.picture.height != height) {
            this.release();
            this.picture = new SunflowerImage(this.ctx, "hands", PICTURE_FORMAT, width, height, USAGE);
        }

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        boolean glows = holdsLight && config.bloom && config.bloomStrength > 0;
        if (glows == (this.glow != null)) {
            return;
        }
        if (!glows) {
            this.releaseGlow();
            return;
        }

        int halfWidth = Math.max(width / 2, 1);
        int halfHeight = Math.max(height / 2, 1);
        int levels = new BloomPyramid(width, height).levels();
        this.pyramid = new SunflowerImage(
                this.ctx, "light of the hands, halved", LIGHT_FORMAT, halfWidth, halfHeight, USAGE, levels);
        this.glow = new SunflowerImage(this.ctx, "glow of the hands", LIGHT_FORMAT,
                Math.max(width / GLOW_DIVISOR, 1), Math.max(height / GLOW_DIVISOR, 1), USAGE);
    }

    /** Keeps the light at the camera from going on from what it was, as after a change of worlds. */
    public void resetHistory() {
        this.lastLightNs = 0;
    }

    /** For a frame without hands. The next ones are then in light that nothing is known of. */
    public void skipFrame() {
        this.hands = null;
        this.lastLightNs = 0;
        this.releaseGlow();
    }

    private void releaseGlow() {
        if (this.glow != null) {
            this.glow.close();
            this.pyramid.close();
            this.glow = null;
            this.pyramid = null;
        }
    }

    /** Gathers light after the radiance cache resolve, alongside the world's sun shadows. */
    public void recordLight(VkCommandBuffer cb, int frame, HandArea area) {
        long now = System.nanoTime();
        float secondsPassed = this.lastLightNs == 0
                ? NO_PREVIOUS_FRAME
                : (float) ((now - this.lastLightNs) / NS_PER_SECOND);
        this.lastLightNs = now;

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        boolean glows = this.glow != null;
        this.hands = new Hands(area, glows);
        new Std140Writer(this.settings[frame].mapped())
                .put(area.x(), area.y())
                .put(area.width(), area.height())
                .put(this.picture.width, this.picture.height)
                .put(secondsPassed)
                .put(config.saturation)
                .put(config.hueKeeping)
                .put(config.vignette ? 1 : 0)
                .put(config.eyeAdaptation ? config.eyeAdaptationStrength : 0)
                .put(glows ? config.bloomStrength : 0)
                .put(glows && config.bloomFog ? 1 : 0)
                .put(area.gapStart())
                .put(area.gapEnd());

        ComputePipeline lightAtCamera = this.pipelines.get(Stage.LIGHT);
        lightAtCamera.descriptors.buffer(0, this.eyeLight);
        lightAtCamera.dispatch(cb, frame, LIGHT_GROUPS * LIGHT_THREADS_PER_SIDE, LIGHT_THREADS_PER_SIDE);
        this.ctx.profiler.mark(cb, Section.POST, "hand light");
    }

    /** After a compute barrier, folds the groups into the running average. */
    public void resolveLight(VkCommandBuffer cb, int frame) {
        ComputePipeline resolve = this.pipelines.get(Stage.RESOLVE);
        resolve.descriptors.buffer(0, this.settings[frame]);
        resolve.descriptors.buffer(1, this.eyeLight);
        resolve.dispatch(cb, frame, 1, 1);
    }

    /**
     * Draws the hands after the light and exposure are ready. The caller orders this before {@link #draw}.
     *
     * @param translucent whether the TLAS contains translucent hand geometry
     * @param exposure    what {@code PostProcessPass} exposes this frame's picture by
     * @param light       borrowed post-processing scratch at least as large as the display
     */
    public void record(VkCommandBuffer cb, int frame, boolean translucent, SunflowerBuffer exposure,
                       SunflowerImage light) {
        HandArea area = this.hands.area();
        ComputePipeline lit = this.pipelines.get(translucent ? Stage.HANDS : Stage.OPAQUE);
        lit.descriptors.buffer(0, this.settings[frame]);
        lit.descriptors.buffer(1, this.eyeLight);
        lit.descriptors.buffer(2, exposure);
        lit.descriptors.image(3, this.picture.view, 0);
        lit.descriptors.image(4, light.view, 0);
        lit.dispatch(cb, frame, area.width(), area.height());

        if (this.hands.glow()) {
            this.ctx.barriers.computeToCompute(cb);
            this.recordGlow(cb, frame, light);
        }
        this.ctx.profiler.mark(cb, Section.POST, "hands");
    }

    private void recordGlow(VkCommandBuffer cb, int frame, SunflowerImage light) {
        ComputePipeline source = this.pipelines.get(Stage.GLOW_SOURCE);
        source.descriptors.buffer(0, this.settings[frame]);
        source.descriptors.image(1, light.view, 0);
        source.descriptors.image(2, this.pyramid.levelView(0), 0);
        source.dispatch(cb, frame, this.pyramid.width, this.pyramid.height);
        this.ctx.barriers.computeToCompute(cb);

        this.bloom.record(cb, frame, this.pyramid, this.sampler);

        ComputePipeline blur = this.pipelines.get(Stage.GLOW);
        blur.descriptors.buffer(0, this.settings[frame]);
        blur.descriptors.image(1, this.pyramid.view, this.sampler);
        blur.descriptors.image(2, this.glow.view, 0);
        blur.dispatch(cb, frame, this.glow.width, this.glow.height);
    }

    /** Only glow needs a sample of the world. The SDR frame generator keeps that picture already. */
    public void prepareBackdrop(boolean generates) {
        boolean needsCopy = this.hands != null && this.hands.glow() && !generates;
        if (!needsCopy && this.behind != null) {
            this.behind.close();
            this.behind = null;
        } else if (needsCopy && this.behind == null) {
            this.behind = new SunflowerImage(this.ctx, "picture behind the hands", PICTURE_FORMAT,
                    this.picture.width, this.picture.height,
                    VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        }
    }

    /**
     * Lays the hands of the last {@link #record} over vanilla's main target, which is as large as the display, once.
     * Does nothing without any. The caller has to order it after whatever else has drawn there or read from there.
     *
     * @param backdrop SDR world snapshot, or zero to copy the world here if a hand glows
     * @param targetImage its {@code RGBA8} colour image, in {@code VK_IMAGE_LAYOUT_GENERAL}
     * @param targetView  a view of that
     */
    public void draw(VkCommandBuffer cb, long backdrop, long targetImage, long targetView) {
        Hands drawn = this.hands;
        this.hands = null;
        if (drawn == null) {
            return;
        }

        HandArea area = drawn.area();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!drawn.glow()) {
                // The shader only samples this binding for glow, but the descriptor must still be valid.
                backdrop = this.picture.view;
            } else if (backdrop == VK12.VK_NULL_HANDLE) {
                VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
                region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.extent().set(this.picture.width, this.picture.height, 1);
                VK12.vkCmdCopyImage(cb, targetImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
                        this.behind.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
                this.ctx.barriers.copyToOverlay(cb);
                this.ctx.profiler.count("hand copy pixels", (long) this.picture.width * this.picture.height);
                this.ctx.profiler.mark(cb, Section.POST, "hand copy");
                backdrop = this.behind.view;
            }

            this.overlay.descriptors.image(0, this.picture.view, 0);
            this.overlay.descriptors.image(1, backdrop, 0);
            this.overlay.descriptors.image(2, drawn.glow() ? this.glow.view : this.picture.view, this.sampler);
            ByteBuffer pushConstants = stack.calloc(LAYER_BYTES)
                    .putInt(area.x()).putInt(area.y())
                    .putInt(area.width()).putInt(area.height())
                    .putFloat(this.picture.width).putFloat(this.picture.height)
                    .putInt(drawn.glow() ? 1 : 0)
                    .putInt(this.drawnFrames++)
                    .flip();
            this.overlay.draw(cb, this.picture.width, this.picture.height, targetView, VK12.VK_NULL_HANDLE,
                    pushConstants, VERTICES_PER_LAYER, 1);
        }
    }

    /** Whether {@link #draw} has anything to draw. */
    public boolean hasHands() {
        return this.hands != null;
    }

    public long imageBytes() {
        return this.images().mapToLong(image -> image.sizeBytes).sum();
    }

    private Stream<SunflowerImage> images() {
        return Stream.of(this.picture, this.behind, this.pyramid, this.glow).filter(Objects::nonNull);
    }

    public void release() {
        this.images().forEach(SunflowerImage::close);
        this.hands = null;
        this.picture = null;
        this.behind = null;
        this.pyramid = null;
        this.glow = null;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
        this.bloom.close();
        this.pipelines.values().forEach(ComputePipeline::close);
        if (this.overlay != null) {
            this.overlay.close();
        }
        this.eyeLight.close();
        Arrays.stream(this.settings).forEach(SunflowerBuffer::close);
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
