package com.synsenetwork.sunflower.client.render.hand;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.SceneBindings;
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
 * <p>A frame comes in two steps: {@link #record} gathers the light at the camera and draws the hands into a picture
 * of their own, see {@code hand_light_pass.slang} and {@code hand_pass.slang}, and {@link #draw} lays that over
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
        LIGHT("hand/hand_light_pass", UNIFORMS, BUFFER),
        /** Draws the hands in that light, as long as nothing of them lets light through. */
        OPAQUE("hand/hand_opaque_pass", UNIFORMS, BUFFER, BUFFER, OUTPUT, OUTPUT),
        /** Draws them with what they hold of glass and the like, in place of {@link #OPAQUE}. */
        HANDS("hand/hand_pass", UNIFORMS, BUFFER, BUFFER, OUTPUT, OUTPUT),
        /** Halves their light into the first level of a pyramid. */
        GLOW_SOURCE("hand/hand_glow_source_pass", UNIFORMS, IMAGE, OUTPUT),
        /** Halves one level of it into the next, as the picture's bloom does. */
        DOWNSAMPLE("post/bloom/bloom_downsample_pass", SAMPLED, OUTPUT),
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
    private static final int EYE_LIGHT_BYTES = 160;
    /** One workgroup, which is all of {@code hand_light_pass.slang}. */
    private static final int LIGHT_THREADS_PER_SIDE = 8;
    /** {@code Layer} in {@code hand_overlay_pass.slang}. */
    private static final int LAYER_BYTES = 32;
    private static final int VERTICES_PER_LAYER = 6;
    /** A glow is soft enough for a quarter of the display's pixels each way. */
    private static final int GLOW_DIVISOR = 4;

    private static final int PICTURE_FORMAT = VK12.VK_FORMAT_R8G8B8A8_UNORM;
    private static final int LIGHT_FORMAT = VK12.VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;

    private static final double NS_PER_SECOND = 1e9;
    /** For a frame that has no light of one before it to go on from. */
    private static final float NO_PREVIOUS_FRAME = -1;

    /** What {@link #record} leaves for {@link #draw}. */
    private record Hands(HandArea area, boolean glow) {
    }

    private final SunflowerVulkanContext ctx;
    private final long sampler;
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
        this.sampler = ctx.createLinearSampler("hands");

        for (int i = 0; i < this.settings.length; i++) {
            this.settings[i] = SunflowerBuffer.hostVisible(
                    ctx, "hand settings", SETTINGS_BYTES, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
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
    public void resize(int width, int height) {
        if (this.picture != null && this.picture.width == width && this.picture.height == height) {
            return;
        }

        this.release();
        this.picture = new SunflowerImage(this.ctx, "hands", PICTURE_FORMAT, width, height, USAGE);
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
    }

    /**
     * Draws this frame's hands into their picture. Only after {@link #resize}, and after the dispatches that the
     * world's light and the exposure come from. The caller has to order {@link #draw} after this.
     *
     * @param area       where the display shows them
     * @param translucent whether the TLAS contains translucent hand geometry
     * @param holdsLight whether one of them holds something that lights the world
     * @param light      borrowed post-processing scratch at least as large as the display
     * @param exposure   what {@code PostProcessPass} exposes this frame's picture by
     */
    public void record(VkCommandBuffer cb, int frame, HandArea area, boolean translucent, boolean holdsLight,
                       SunflowerBuffer exposure, SunflowerImage light) {
        long now = System.nanoTime();
        float secondsPassed = this.lastLightNs == 0
                ? NO_PREVIOUS_FRAME
                : (float) ((now - this.lastLightNs) / NS_PER_SECOND);
        this.lastLightNs = now;

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        // Only what is as bright as a light shows its bloom, and the glow has its cost for all of the display.
        boolean glows = holdsLight && config.bloom && config.bloomStrength > 0;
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
        lightAtCamera.descriptors.buffer(0, this.settings[frame]);
        lightAtCamera.descriptors.buffer(1, this.eyeLight);
        lightAtCamera.dispatch(cb, frame, LIGHT_THREADS_PER_SIDE, LIGHT_THREADS_PER_SIDE);
        this.ctx.barriers.computeToCompute(cb);

        ComputePipeline lit = this.pipelines.get(translucent ? Stage.HANDS : Stage.OPAQUE);
        lit.descriptors.buffer(0, this.settings[frame]);
        lit.descriptors.buffer(1, this.eyeLight);
        lit.descriptors.buffer(2, exposure);
        lit.descriptors.image(3, this.picture.view, 0);
        lit.descriptors.image(4, light.view, 0);
        lit.dispatch(cb, frame, area.width(), area.height());

        if (glows) {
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

        ComputePipeline downsample = this.pipelines.get(Stage.DOWNSAMPLE);
        for (int level = 1; level < this.pyramid.levels(); level++) {
            downsample.descriptors.image(0, this.pyramid.levelView(level - 1), this.sampler);
            downsample.descriptors.image(1, this.pyramid.levelView(level), 0);
            downsample.dispatch(cb, frame,
                    Math.max(this.pyramid.width >> level, 1), Math.max(this.pyramid.height >> level, 1));
            this.ctx.barriers.computeToCompute(cb);
        }

        ComputePipeline blur = this.pipelines.get(Stage.GLOW);
        blur.descriptors.buffer(0, this.settings[frame]);
        blur.descriptors.image(1, this.pyramid.view, this.sampler);
        blur.descriptors.image(2, this.glow.view, 0);
        blur.dispatch(cb, frame, this.glow.width, this.glow.height);
    }

    /** The frame generator already keeps exactly the picture the hands blend over. */
    public void prepareBackdrop(boolean generates) {
        if (generates && this.behind != null) {
            this.behind.close();
            this.behind = null;
        } else if (!generates && this.hands != null && this.behind == null) {
            this.behind = new SunflowerImage(this.ctx, "picture behind the hands", PICTURE_FORMAT,
                    this.picture.width, this.picture.height,
                    VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        }
    }

    /**
     * Lays the hands of the last {@link #record} over vanilla's main target, which is as large as the display, once.
     * Does nothing without any. The caller has to order it after whatever else has drawn there or read from there.
     *
     * @param backdrop freshly copied world view, or zero to copy the covered area here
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
        // A glow reaches further than the hands, and nothing says how far.
        HandArea covered = drawn.glow() ? new HandArea(0, 0, this.picture.width, this.picture.height) : area;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (backdrop == VK12.VK_NULL_HANDLE) {
                VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
                region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
                region.srcOffset().set(covered.x(), covered.y(), 0);
                region.dstOffset().set(covered.x(), covered.y(), 0);
                region.extent().set(covered.width(), covered.height(), 1);
                VK12.vkCmdCopyImage(cb, targetImage, VK12.VK_IMAGE_LAYOUT_GENERAL,
                        this.behind.handle, VK12.VK_IMAGE_LAYOUT_GENERAL, region);
                this.ctx.barriers.copyToOverlay(cb);
                this.ctx.profiler.count("hand copy pixels", (long) covered.width() * covered.height());
                this.ctx.profiler.mark(cb, Section.POST, "hand copy");
                backdrop = this.behind.view;
            }

            this.overlay.descriptors.image(0, this.picture.view, 0);
            this.overlay.descriptors.image(1, backdrop, 0);
            this.overlay.descriptors.image(2, this.glow.view, this.sampler);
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
        this.pipelines.values().forEach(ComputePipeline::close);
        if (this.overlay != null) {
            this.overlay.close();
        }
        this.eyeLight.close();
        Arrays.stream(this.settings).forEach(SunflowerBuffer::close);
        this.ctx.queueForDestroy(() -> VK12.vkDestroySampler(this.ctx.vkDevice(), this.sampler, null));
    }
}
