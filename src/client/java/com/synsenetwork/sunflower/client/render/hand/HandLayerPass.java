package com.synsenetwork.sunflower.client.render.hand;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.post.BloomDownsample;
import com.synsenetwork.sunflower.client.render.post.BloomPyramid;
import com.synsenetwork.sunflower.client.scene.dynamic.HandArea;
import com.synsenetwork.sunflower.client.vulkan.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.vulkan.memory.ImageSlot;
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
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.BUFFER;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.IMAGE;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.OUTPUT;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.SAMPLED;
import static com.synsenetwork.sunflower.client.vulkan.pipeline.DescriptorSets.Binding.UNIFORMS;

/**
 * Draws the player's hands and what they hold as a layer over the finished picture, where vanilla draws its own. The
 * traced picture has all of the world that way, also behind the hands, which the frame warp and generated frames need:
 * both show what a hand has hidden a moment ago.
 *
 * <p>{@link #recordLight} gathers light at the camera alongside the world's light, see {@code hand_light_pass.slang}.
 * {@link #record} draws the hands into a picture of their own and {@link #draw} lays that over
 * vanilla's main target, see {@code hand_overlay_pass.slang}. A light in the hands glows as bloom would make it, which
 * the layer has to do for itself, see {@code hand_glow_pass.slang}. Takes no memory for images until {@link #resize}.
 */
public final class HandLayerPass implements AutoCloseable {
    /** The dispatches, in the order they run. Those from {@link #GLOW_SOURCE} on only for hands that glow. */
    private enum Stage {
        /** Gathers the light at the camera. */
        LIGHT("hand/hand_light_pass", UNIFORMS, BUFFER),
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
    /** One workgroup, which is all of {@code hand_light_pass.slang}. */
    private static final int LIGHT_THREADS_PER_SIDE = 8;
    /** {@code Layer} in {@code hand_overlay_pass.slang}. */
    private static final int LAYER_BYTES = 32;
    private static final int VERTICES_PER_LAYER = 6;
    /** A glow is soft enough for a quarter of the display's pixels each way. */
    private static final int GLOW_DIVISOR = 4;

    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R8G8B8A8_UNORM;
    private static final int LIGHT_FORMAT = VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32;

    private static final double NS_PER_SECOND = 1e9;
    /** For a frame that has no light of one before it to go on from. */
    private static final float NO_PREVIOUS_FRAME = -1;

    /** What {@link #record} leaves for {@link #draw}. */
    private record Hands(HandArea area, boolean glow) {
    }

    private final SunflowerVulkanContext ctx;
    private final BloomDownsample bloom;
    private final FrameBuffers settings;
    /** Stays on the GPU, which gathers the light and uses it. */
    private final SunflowerBuffer eyeLight;
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    /** Only {@code null} if it has failed to load. */
    private GraphicsPipeline overlay;
    /** As large as the display. */
    private final ImageSlot picture;
    /** What vanilla's main target shows where the layer goes, before it does. */
    private final ImageSlot behind;
    /** The hand light in half its size, in a quarter, and so on. */
    private final ImageSlot pyramid;
    private final ImageSlot glow;
    /** Whether a hand holds a light this frame, with {@link #glow} there for it. */
    private boolean glows;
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
        this.settings = new FrameBuffers(
                ctx, "hand settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        this.picture = new ImageSlot(ctx, "hands", PICTURE_FORMAT);
        this.behind = new ImageSlot(ctx, "picture behind the hands", PICTURE_FORMAT,
                VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        this.pyramid = new ImageSlot(ctx, "light of the hands, halved", LIGHT_FORMAT);
        this.glow = new ImageSlot(ctx, "glow of the hands", LIGHT_FORMAT);
        this.eyeLight = SunflowerBuffer.deviceLocal(
                ctx, "light at the camera", EYE_LIGHT_BYTES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);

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
        this.picture.fit(width, height);

        // Kept while bloom is on, so that taking a torch in hand doesn't wait for new images.
        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        boolean blooms = config.bloom && config.bloomStrength > 0;
        this.glows = holdsLight && blooms;
        if (!blooms) {
            this.releaseGlow();
            return;
        }

        this.pyramid.fitLevels(
                Math.max(width / 2, 1), Math.max(height / 2, 1), new BloomPyramid(width, height).levels());
        this.glow.fit(Math.max(width / GLOW_DIVISOR, 1), Math.max(height / GLOW_DIVISOR, 1));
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
        this.pyramid.release();
        this.glow.release();
    }

    /** Gathers light after the radiance cache resolve, alongside the world's sun shadows. */
    public void recordLight(VkCommandBuffer cb, int frame, HandArea area) {
        long now = System.nanoTime();
        float secondsPassed = this.lastLightNs == 0
                ? NO_PREVIOUS_FRAME
                : (float) ((now - this.lastLightNs) / NS_PER_SECOND);
        this.lastLightNs = now;

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        SunflowerImage picture = this.picture.get();
        this.hands = new Hands(area, this.glows);
        new Std140Writer(this.settings.get(frame).mapped())
                .put(area.x(), area.y())
                .put(area.width(), area.height())
                .put(picture.width, picture.height)
                .put(secondsPassed)
                .put(config.saturation)
                .put(config.hueKeeping)
                .put(config.vignette ? 1 : 0)
                .put(config.eyeAdaptation ? config.eyeAdaptationStrength : 0)
                .put(this.glows ? config.bloomStrength : 0)
                .put(this.glows && config.bloomFog ? 1 : 0)
                .put(area.gapStart())
                .put(area.gapEnd());

        ComputePipeline lightAtCamera = this.pipelines.get(Stage.LIGHT);
        lightAtCamera.descriptors.buffer(0, this.settings.get(frame));
        lightAtCamera.descriptors.buffer(1, this.eyeLight);
        lightAtCamera.dispatch(cb, frame, LIGHT_THREADS_PER_SIDE, LIGHT_THREADS_PER_SIDE);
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
        lit.descriptors.buffer(0, this.settings.get(frame));
        lit.descriptors.buffer(1, this.eyeLight);
        lit.descriptors.buffer(2, exposure);
        lit.descriptors.image(3, this.picture.get());
        lit.descriptors.image(4, light);
        lit.dispatch(cb, frame, area.width(), area.height());

        if (this.hands.glow()) {
            this.ctx.barriers.computeToCompute(cb);
            this.recordGlow(cb, frame, light);
        }
        this.ctx.profiler.mark(cb, Section.POST, "hands");
    }

    private void recordGlow(VkCommandBuffer cb, int frame, SunflowerImage light) {
        SunflowerImage pyramid = this.pyramid.get();
        ComputePipeline source = this.pipelines.get(Stage.GLOW_SOURCE);
        source.descriptors.buffer(0, this.settings.get(frame));
        source.descriptors.image(1, light);
        source.descriptors.image(2, pyramid.levelView(0));
        source.dispatch(cb, frame, pyramid.width, pyramid.height);
        this.ctx.barriers.computeToCompute(cb);

        this.bloom.record(cb, frame, pyramid);

        SunflowerImage glow = this.glow.get();
        ComputePipeline blur = this.pipelines.get(Stage.GLOW);
        blur.descriptors.buffer(0, this.settings.get(frame));
        blur.descriptors.image(1, pyramid);
        blur.descriptors.image(2, glow);
        blur.dispatch(cb, frame, glow.width, glow.height);
    }

    /** Only glow needs a sample of the world. The SDR frame generator keeps that picture already. */
    public void prepareBackdrop(boolean generates) {
        if (this.hands != null && this.hands.glow() && !generates) {
            this.behind.fit(this.picture.get().width, this.picture.get().height);
        } else {
            this.behind.release();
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
        SunflowerImage picture = this.picture.get();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!drawn.glow()) {
                // The shader only samples this binding for glow, but the descriptor must still be valid.
                backdrop = picture.view;
            } else if (backdrop == VK12.VK_NULL_HANDLE) {
                VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
                region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.extent().set(picture.width, picture.height, 1);
                VK12.vkCmdCopyImage(cb, targetImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
                        this.behind.get().handle, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
                this.ctx.barriers.copyToOverlay(cb);
                this.ctx.profiler.count("hand copy pixels", (long) picture.width * picture.height);
                this.ctx.profiler.mark(cb, Section.POST, "hand copy");
                backdrop = this.behind.get().view;
            }

            this.overlay.descriptors.image(0, picture);
            this.overlay.descriptors.image(1, backdrop);
            this.overlay.descriptors.image(2, drawn.glow() ? this.glow.get() : picture);
            ByteBuffer pushConstants = stack.calloc(LAYER_BYTES)
                    .putInt(area.x()).putInt(area.y())
                    .putInt(area.width()).putInt(area.height())
                    .putFloat(picture.width).putFloat(picture.height)
                    .putInt(drawn.glow() ? 1 : 0)
                    .putInt(this.drawnFrames++)
                    .flip();
            this.overlay.draw(cb, picture.width, picture.height, targetView, VK12.VK_NULL_HANDLE,
                    pushConstants, VERTICES_PER_LAYER, 1);
        }
    }

    /** Whether {@link #draw} has anything to draw. */
    public boolean hasHands() {
        return this.hands != null;
    }

    public long imageBytes() {
        return this.slots().stream().mapToLong(ImageSlot::sizeBytes).sum();
    }

    private List<ImageSlot> slots() {
        return List.of(this.picture, this.behind, this.pyramid, this.glow);
    }

    public void release() {
        this.hands = null;
        this.slots().forEach(ImageSlot::release);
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
        this.settings.close();
    }
}
