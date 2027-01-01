package com.synsenetwork.sunflower.client.render.hand;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.data.HandLayer;
import com.synsenetwork.sunflower.client.data.HandSettings;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.GpuProfiler.Section;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.FrameBuffers;
import com.synsenetwork.sunflower.client.gpu.memory.ImageSlot;
import com.synsenetwork.sunflower.client.gpu.memory.ImageUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageView;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.gpu.pipeline.Binding;
import com.synsenetwork.sunflower.client.gpu.pipeline.ComputePipeline;
import com.synsenetwork.sunflower.client.gpu.pipeline.GraphicsPipeline;
import com.synsenetwork.sunflower.client.render.SceneBindings;
import com.synsenetwork.sunflower.client.render.post.Bloom;
import com.synsenetwork.sunflower.client.scene.dynamic.HandArea;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.synsenetwork.sunflower.client.gpu.pipeline.Binding.BUFFER;
import static com.synsenetwork.sunflower.client.gpu.pipeline.Binding.IMAGE;
import static com.synsenetwork.sunflower.client.gpu.pipeline.Binding.OUTPUT;
import static com.synsenetwork.sunflower.client.gpu.pipeline.Binding.SAMPLED;
import static com.synsenetwork.sunflower.client.gpu.pipeline.Binding.UNIFORMS;

/**
 * Draws the player's hands and what they hold as a layer over the finished picture, where vanilla draws its own. The
 * traced picture has all of the world that way, also behind the hands, which the frame warp and generated frames need:
 * both show what a hand has hidden a moment ago.
 *
 * <p>{@link #recordLight} gathers light at the camera alongside the world's light, see {@code hand_light_pass.slang}.
 * {@link #record} draws the hands into a picture of their own and {@link #draw} lays that over
 * vanilla's main target, see {@code hand_overlay_pass.slang}. A light in the hands glows as bloom would make it, which
 * the layer has to do for itself, see {@code hand_glow_pass.slang}. Takes no memory for images in frames without hands.
 */
public final class HandLayerPass implements AutoCloseable {
    /** The dispatches, in the order they run. Those from {@link #GLOW_SOURCE} on only for hands that glow. */
    private enum Stage {
        /** Gathers the light at the camera. */
        LIGHT("hand/hand_light_pass", UNIFORMS, BUFFER),
        /** Draws the hands in that light. */
        HANDS("hand/hand_pass", UNIFORMS, BUFFER, BUFFER, OUTPUT, OUTPUT),
        /** Halves their light for the bloom. */
        GLOW_SOURCE("hand/hand_glow_source_pass", UNIFORMS, IMAGE, OUTPUT),
        /** Grades that bloom for the display. */
        GLOW("hand/hand_glow_pass", UNIFORMS, SAMPLED, OUTPUT);

        private final String file;
        private final Binding[] bindings;

        Stage(String file, Binding... bindings) {
            this.file = file;
            this.bindings = bindings;
        }
    }

    /** {@code EyeLight} in {@code eye_light.slang}. */
    private static final int EYE_LIGHT_BYTES = 160;
    /** One workgroup, which is all of {@code hand_light_pass.slang}. */
    private static final int LIGHT_THREADS_PER_SIDE = 8;
    private static final int VERTICES_PER_LAYER = 6;
    /** A glow is soft enough for a quarter of the display's pixels each way. */
    private static final int GLOW_DIVISOR = 4;

    private static final PixelFormat PICTURE_FORMAT = PixelFormat.RGBA8;
    private static final PixelFormat LIGHT_FORMAT = PixelFormat.R11G11B10F;

    private static final double NS_PER_SECOND = 1e9;
    /** For a frame that has no light of one before it to go on from. */
    private static final float NO_PREVIOUS_FRAME = -1;

    /** @param glow whether one of them holds a light, with {@link HandLayerPass#glow} there for it */
    private record Hands(HandArea area, boolean glow) {
    }

    private final Gpu gpu;
    /** Without images while bloom is off. */
    private final Bloom bloom;
    private final FrameBuffers settings;
    /** Stays on the GPU, which gathers the light and uses it. */
    private final SunflowerBuffer eyeLight;
    private final Map<Stage, ComputePipeline> pipelines = new EnumMap<>(Stage.class);
    private final GraphicsPipeline overlay;
    /** As large as the display. */
    private final ImageSlot picture;
    /** What vanilla's main target shows where the layer goes, before it does. */
    private final ImageSlot behind;
    private final ImageSlot glow;
    /** This frame's hands, {@code null} once they are drawn or if there are none. */
    private @Nullable Hands hands;
    /** 0 if the last frame had no hands. */
    private long lastLightNs;
    private int drawnFrames;
    private boolean closed;

    public HandLayerPass(Gpu gpu, SceneBindings scene) {
        this.gpu = gpu;
        this.bloom = new Bloom(gpu, scene, "bloom of the hands");
        this.settings = new FrameBuffers(
                gpu, "hand settings", HandSettings.SIZE_BYTES, BufferUse.UNIFORMS);
        this.picture = new ImageSlot(gpu, "hands", PICTURE_FORMAT);
        this.behind = new ImageSlot(gpu, "picture behind the hands", PICTURE_FORMAT, ImageUse.COPY_TARGET);
        this.glow = new ImageSlot(gpu, "glow of the hands", LIGHT_FORMAT);
        this.eyeLight = SunflowerBuffer.deviceLocal(
                gpu, "light at the camera", EYE_LIGHT_BYTES, BufferUse.STORAGE);
        for (Stage stage : Stage.values()) {
            this.pipelines.put(stage, new ComputePipeline(gpu, stage.file, scene.descriptors, stage.bindings));
        }
        this.overlay = new GraphicsPipeline(gpu, "hand/hand_overlay_pass", GraphicsPipeline.Output.OVERLAY,
                HandLayer.SIZE_BYTES, IMAGE, IMAGE, SAMPLED);
    }

    /**
     * Outside of the frame's command buffers, as new images need commands of their own.
     *
     * @param area       where the display shows the hands, {@code null} if it doesn't
     * @param width      of the display
     * @param holdsLight whether one of them holds something that glows
     */
    public void beginFrame(@Nullable HandArea area, int width, int height, boolean holdsLight) {
        if (area == null) {
            // Nothing is known of the light that the next ones are in.
            this.lastLightNs = 0;
            this.release();
            return;
        }

        // Kept while bloom is on, so that taking a torch in hand doesn't wait for new images.
        boolean blooms = SunflowerConfig.HANDLER.instance().bloomStrength > 0;
        this.hands = new Hands(area, holdsLight && blooms);
        this.picture.fit(width, height);
        if (blooms) {
            this.bloom.fit(width, height);
            this.glow.fit(Math.max(width / GLOW_DIVISOR, 1), Math.max(height / GLOW_DIVISOR, 1));
        } else {
            this.bloom.release();
            this.glow.release();
        }
    }

    /** Keeps the light at the camera from going on from what it was, as after a change of worlds. */
    public void resetHistory() {
        this.lastLightNs = 0;
    }

    /** Gathers light, alongside the rays for that of the world. Does nothing without any hands. */
    public void recordLight(GpuCommands commands) {
        if (this.hands == null) {
            return;
        }

        long now = System.nanoTime();
        float secondsPassed = this.lastLightNs == 0
                ? NO_PREVIOUS_FRAME
                : (float) ((now - this.lastLightNs) / NS_PER_SECOND);
        this.lastLightNs = now;

        SunflowerConfig config = SunflowerConfig.HANDLER.instance();
        SunflowerImage picture = this.picture.get();
        HandArea area = this.hands.area();
        this.settings.write(new HandSettings(area.x(), area.y(), area.width(), area.height(),
                picture.width, picture.height, secondsPassed, config.saturation, config.vignette,
                config.eyeAdaptationStrength, this.hands.glow() ? config.bloomStrength : 0));

        ComputePipeline lightAtCamera = this.pipelines.get(Stage.LIGHT);
        lightAtCamera.descriptors.buffer(0, this.settings.get());
        lightAtCamera.descriptors.buffer(1, this.eyeLight);
        lightAtCamera.dispatch(commands, LIGHT_THREADS_PER_SIDE, LIGHT_THREADS_PER_SIDE);
    }

    /**
     * Draws the hands after the light and exposure are ready. The caller orders this before {@link #draw}.
     *
     * @param exposure what {@code PostProcessPass} exposes this frame's picture by
     * @param light    borrowed post-processing scratch at least as large as the display
     */
    public void record(GpuCommands commands, SunflowerBuffer exposure, SunflowerImage light) {
        HandArea area = this.hands.area();
        ComputePipeline lit = this.pipelines.get(Stage.HANDS);
        lit.descriptors.buffer(0, this.settings.get());
        lit.descriptors.buffer(1, this.eyeLight);
        lit.descriptors.buffer(2, exposure);
        lit.descriptors.image(3, this.picture.get());
        lit.descriptors.image(4, light);
        lit.dispatch(commands, area.width(), area.height());

        if (this.hands.glow()) {
            commands.barriers.computeToCompute();
            this.recordGlow(commands, light);
        }
        commands.mark(Section.POST, "hands");
    }

    private void recordGlow(GpuCommands commands, SunflowerImage light) {
        SunflowerImage bloom = this.bloom.image();
        ComputePipeline source = this.pipelines.get(Stage.GLOW_SOURCE);
        source.descriptors.buffer(0, this.settings.get());
        source.descriptors.image(1, light);
        source.descriptors.image(2, bloom.levelView(0));
        source.dispatch(commands, bloom.width, bloom.height);

        this.bloom.record(commands);
        commands.barriers.computeToCompute();

        SunflowerImage glow = this.glow.get();
        ComputePipeline grade = this.pipelines.get(Stage.GLOW);
        grade.descriptors.buffer(0, this.settings.get());
        grade.descriptors.image(1, bloom);
        grade.descriptors.image(2, glow);
        grade.dispatch(commands, glow.width, glow.height);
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
     * @param backdrop SDR world snapshot, or {@code null} to copy the world here if a hand glows
     * @param target   its color
     */
    public void draw(GpuCommands commands, @Nullable ImageView backdrop, ImageView target) {
        Hands drawn = this.hands;
        this.hands = null;
        if (drawn == null) {
            return;
        }

        HandArea area = drawn.area();
        SunflowerImage picture = this.picture.get();
        if (!drawn.glow()) {
            // The shader only samples this binding for glow, but the descriptor must still be valid.
            backdrop = picture.view;
        } else if (backdrop == null) {
            commands.copy(target, this.behind.get());
            commands.barriers.copyToOverlay();
            this.gpu.profiler.count("hand copy pixels", (long) picture.width * picture.height);
            commands.mark(Section.POST, "hand copy");
            backdrop = this.behind.get().view;
        }

        this.overlay.descriptors.image(0, picture);
        this.overlay.descriptors.image(1, backdrop);
        this.overlay.descriptors.image(2, drawn.glow() ? this.glow.get() : picture);
        HandLayer layer = new HandLayer(area.x(), area.y(), area.width(), area.height(),
                picture.width, picture.height, drawn.glow(), this.drawnFrames++);
        this.overlay.draw(commands, target, null, layer, VERTICES_PER_LAYER, 1);
    }

    /** Whether {@link #draw} has anything to draw. */
    public boolean hasHands() {
        return this.hands != null;
    }

    public long imageBytes() {
        return this.slots().stream().mapToLong(ImageSlot::sizeBytes).sum() + this.bloom.imageBytes();
    }

    private List<ImageSlot> slots() {
        return List.of(this.picture, this.behind, this.glow);
    }

    public void release() {
        this.hands = null;
        this.slots().forEach(ImageSlot::release);
        this.bloom.release();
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
        this.overlay.close();
        this.eyeLight.close();
        this.settings.close();
    }
}
