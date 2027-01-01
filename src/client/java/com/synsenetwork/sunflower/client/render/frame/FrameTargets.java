package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.BufferUse;
import com.synsenetwork.sunflower.client.gpu.memory.ImageSlot;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The images between the passes of a frame, as large as the traced picture or a fraction of it, all in
 * {@code VK_IMAGE_LAYOUT_GENERAL}, and the reservoirs. Encodings that shaders share are in {@code frame.slang}.
 * Normals, view depth and motion vectors are laid out as the denoisers and upscalers of the vendors take them.
 */
public final class FrameTargets implements AutoCloseable {
    /** Every image that only lives for one frame, or for two if {@link #isKept}. */
    public enum Target {
        /** sRGB texture times tint; alpha is the kind of surface, {@code KIND_*}. */
        ALBEDO("albedo", PixelFormat.RGBA8),
        /** World-space shading normal (geometric on plants for NRD) and linear roughness, 0 in the sky. */
        NORMAL_ROUGHNESS("normal roughness", PixelFormat.RGBA16F),
        /** Linear depth, negative in front of the camera, {@code SKY_VIEW_Z} in the sky. */
        VIEW_Z("view depth", PixelFormat.R32F),
        /**
         * Previous minus current UV, previous minus current view depth, and 1 on dynamic geometry, 0.75 on particles
         * or the kind of foliage, see {@code encodeFoliage} in {@code foliage.slang}.
         */
        MOTION_VECTORS("motion vectors", PixelFormat.RGBA16F),
        /**
         * Motion of the layer that shows most in the picture, from translucency_pass.slang. Previous minus current
         * UV, view depth for TAA, and the same dynamic marker as MOTION_VECTORS.
         */
        PICTURE_MOTION("picture motion", PixelFormat.RGBA16F),
        /** Octahedral geometric normal (shading on plants), sky light, block light. See swapPlantNormals in Slang. */
        SURFACE_META("surface meta", PixelFormat.RGBA8),
        /**
         * How far refraction has moved the surface from where the camera ray would have met it, or in the sky how much
         * it has turned the ray. Two half floats in the plane of the view or an octahedral direction, then the
         * full float distance to the water, 0 without any. See refraction.slang.
         */
        REFRACTION("refraction", PixelFormat.RG32UI),
        /**
         * Light of all translucent surfaces, gamma-encoded, and how far away the nearest one is, 0 without one. The
         * G-buffer pass leaves 0 in alpha for no layer, a positive distance to request a layer search or
         * a single water hit with negative alpha, see {@code waterLayer} in {@code ray_traversal.slang}.
         */
        TRANSLUCENT_ADD("translucent light", PixelFormat.RGBA16F),
        /**
         * Light on the water, glass or smoke that shows most in each square of pixels, before its color, and how far
         * away it comes from in blocks. See layer_light.slang.
         */
        LAYER_LIGHT("light on water, glass and smoke", PixelFormat.RGBA16F, 2),
        /**
         * Its geometric normal, and in alpha one of the constants of layer_light.slang. NRD reads that as roughness,
         * which diffuse light has no use for. The next two are as VIEW_Z and MOTION_VECTORS.
         */
        LAYER_NORMAL("normal of water and glass", PixelFormat.RGBA16F, 2),
        LAYER_DEPTH("depth of water and glass", PixelFormat.R32F, 2),
        LAYER_MOTION("motion of water and glass", PixelFormat.RGBA16F, 2),
        /** The same four for what that mirrors, which lies behind the mirror here, and without the sun's light. */
        MIRROR_LIGHT("light in mirrors", PixelFormat.RGBA16F, 2),
        MIRROR_NORMAL("normal in mirrors", PixelFormat.RGBA16F, 2),
        MIRROR_DEPTH("depth in mirrors", PixelFormat.R32F, 2),
        MIRROR_MOTION("motion in mirrors", PixelFormat.RGBA16F, 2),
        /** What they leave of the light in the air behind them, and of the gamma-encoded picture behind them. */
        TRANSLUCENT_MUL("translucent transmission", PixelFormat.R8),
        /** Light that the surface gives off by itself, linear RGB. */
        EMISSION("emission", PixelFormat.R11G11B10F),
        /** Metalness and reflectance, {@code Gloss} in {@code brdf.slang}. */
        MATERIAL("material", PixelFormat.RG8),
        /**
         * How much of the sun's light arrives at the surface, in the color with the most and per color channel, as
         * {@code packSunVisibility} in {@code sun_visibility.slang} stores it.
         */
        SUN_SHADOW("sun shadow", PixelFormat.RGBA8),
        /** How far that shadow has to be blurred in blocks, for {@code FrameDenoisers}. */
        SUN_PENUMBRA("sun penumbra", PixelFormat.R16F),
        /** Light straight from emissive blocks, before it meets the surface's color, and the distance it came from. */
        EMISSIVE_DIFFUSE("emissive diffuse light", PixelFormat.RGBA16F),
        /**
         * Which emissive block lit one pixel of every square, and how much, {@code LightSample} in
         * {@code light_sample.slang}. The next frame compares itself to it.
         */
        LIGHT_SAMPLE("light sample", PixelFormat.RGBA32UI, 3),
        /** How much of that light has come or gone since the previous frame, and how much there is or was. */
        LIGHT_CHANGE("light change", PixelFormat.RG16F, 3),
        /**
         * How much of the past {@code FrameDenoisers} may keep, 1 where the light of emissive blocks is as it was. The
         * next frame adds to it.
         */
        LIGHT_CONFIDENCE("light confidence", PixelFormat.R8, 12),
        /**
         * Where {@code FrameDenoisers} may keep the past of another surface than the one in the pixel now, from 0 to 1.
         * See history_tolerance_pass.slang.
         */
        HISTORY_TOLERANCE("history tolerance", PixelFormat.R8),
        /** Diffuse light before albedo, except direct sun, and how far away it comes from in blocks. */
        DIFFUSE("diffuse light", PixelFormat.RGBA16F),
        /**
         * Where the surface is and how light falls on it, {@code surface_point.slang}. The reservoirs belong to it, so
         * the next frame reads it too.
         */
        SURFACE_POINT("surface point", PixelFormat.RGBA32UI),
        /** Reflected radiance before specular reflectance, except direct sun, and the same distance. */
        SPECULAR("specular light", PixelFormat.RGBA16F),
        /**
         * Lightshafts or the End's beams, linear RGB, and 1. In the Nether the storm's gamma-encoded color instead,
         * and how much it lets through of what is behind.
         */
        VOLUMETRICS("volumetrics", PixelFormat.RGBA16F, 2),
        /** The glow of the air around emissive blocks, as the square of how bright it looks. */
        LIGHT_FOG("colored light fog", PixelFormat.R11G11B10F, 2),
        /** How many blocks the camera can see in each column of {@code air_grid.slang}. */
        AIR_REACH("reach of the air", PixelFormat.R32F, 8),
        /**
         * How much light of the sun, the moon, or the End reaches the air in each cell of {@code air_grid.slang}, and
         * how many frames that is the average of. The next frame adds to it.
         */
        AIR_SUNLIGHT("sunlight in the air", PixelFormat.RGBA16F, 8, 64),
        /**
         * The same for the light of emissive blocks, to the fourth power of how bright it looks, as noise has to be
         * averaged before the root.
         */
        AIR_GLOW("glow in the air", PixelFormat.RGBA16F, 8, 64),
        /**
         * The clouds before everything else, gamma-encoded and without the aurora's glow and blindness, and how much
         * they let through of what is behind. The next frame adds to them.
         */
        CLOUDS("clouds", PixelFormat.RGBA16F),
        /**
         * How far away the first of them are, how many samples they are made of, and how much a surface hides of them,
         * {@code CloudRecord} in {@code cloud_history.slang}.
         */
        CLOUD_RECORD("cloud record", PixelFormat.R32UI),
        /** The scene's linear light, only while a debug view needs it apart, see {@link #sceneLight}. */
        SCENE_LIGHT("scene light", PixelFormat.RGBA16F),
        /**
         * The scene's linear light after temporal anti-aliasing, and how many frames it is made of. The next frame adds
         * to it.
         */
        ANTI_ALIASED("anti-aliased scene light", PixelFormat.RGBA16F),
        /**
         * How fast the surface that it is of moves by itself, as a share of 16 pixels per frame. Where the next frame
         * finds something slower, that was hidden behind it.
         */
        ANTI_ALIASED_SPEED("speed of the anti-aliased surface", PixelFormat.R8),
        /**
         * Reverse-Z depth for {@code HdrOutput.show}, 0 in the sky. Only warp keeps the previous frame.
         */
        DEPTH("depth", PixelFormat.R32F),
        /**
         * What {@code DlssLibrary.Guides} hands to Ray Reconstruction, see reconstruction_guides_pass.slang. The first
         * two are linear RGB, the last one is laid out as PICTURE_MOTION.
         */
        GUIDE_DIFFUSE_ALBEDO("diffuse albedo guide", PixelFormat.R11G11B10F),
        GUIDE_SPECULAR_ALBEDO("specular albedo guide", PixelFormat.R11G11B10F),
        GUIDE_NORMAL_ROUGHNESS("normal roughness guide", PixelFormat.RGBA16F),
        GUIDE_SPECULAR_MOTION("specular motion guide", PixelFormat.RG16F),
        /** What is shown instead of the colour while a debug view is on. */
        DEBUG("debug view", PixelFormat.RGBA8);

        private final String label;
        private final PixelFormat format;
        /** Screen pixels that one texel covers in each direction. */
        private final int divisor;
        /** Slices one behind the other, 1 for an image of the screen. */
        private final int depth;

        Target(String label, PixelFormat format) {
            this(label, format, 1);
        }

        Target(String label, PixelFormat format, int divisor) {
            this(label, format, divisor, 1);
        }

        Target(String label, PixelFormat format, int divisor, int depth) {
            this.label = label;
            this.format = format;
            this.divisor = divisor;
            this.depth = depth;
        }

        /** Whether it is a volume, which shaders sample between its texels. */
        public boolean isVolume() {
            return this.depth > 1;
        }

        /** How many of its texels cover this many pixels. */
        public int texels(int pixels) {
            return Math.ceilDiv(pixels, this.divisor);
        }

        /** Whether any pass writes or reads it in this frame. */
        private boolean isNeeded(FrameView view) {
            return switch (this) {
                case REFRACTION -> view.waterWaves();
                case LAYER_LIGHT, LAYER_NORMAL, LAYER_DEPTH, LAYER_MOTION -> view.layerLight();
                case MIRROR_LIGHT, MIRROR_NORMAL, MIRROR_DEPTH, MIRROR_MOTION -> view.mirrorLight();
                case SUN_PENUMBRA -> view.softSunShadow();
                case HISTORY_TOLERANCE -> view.denoisesDiffuse() || view.denoisesSpecular();
                case DIFFUSE -> view.diffuseLight();
                case SURFACE_POINT -> view.emissiveLights() || view.restirPt();
                case SPECULAR -> view.specularLight();
                case LIGHT_SAMPLE -> view.emissiveLights();
                case LIGHT_CHANGE, LIGHT_CONFIDENCE -> view.lightChanges();
                case VOLUMETRICS, LIGHT_FOG -> view.volumetrics();
                case AIR_REACH, AIR_SUNLIGHT -> view.airGrid();
                case AIR_GLOW -> view.coloredLightFog();
                case CLOUDS, CLOUD_RECORD -> view.clouds();
                case SCENE_LIGHT -> view.picture().debugView() == DebugView.RESTIR_DI
                        || view.picture().debugView() == DebugView.MOTION_REPROJECTION;
                case ANTI_ALIASED, ANTI_ALIASED_SPEED -> view.antiAliases();
                case GUIDE_DIFFUSE_ALBEDO, GUIDE_SPECULAR_ALBEDO, GUIDE_NORMAL_ROUGHNESS, GUIDE_SPECULAR_MOTION ->
                        view.needsGuides();
                case DEBUG -> !view.picture().isFinished();
                default -> true;
            };
        }

        /** Whether the next frame reads it once more. There are two of each then, which take turns. */
        private boolean isKept(FrameView view) {
            return switch (this) {
                case SURFACE_POINT, LIGHT_SAMPLE, LIGHT_CONFIDENCE, AIR_SUNLIGHT, AIR_GLOW, CLOUDS, CLOUD_RECORD,
                        SCENE_LIGHT, ANTI_ALIASED, ANTI_ALIASED_SPEED -> this.isNeeded(view);
                case DEPTH -> view.picture().warps();
                default -> false;
            };
        }
    }

    /**
     * What passes after the G-buffer read of it, the first bindings of their own set, see
     * {@code gbuffer_surface.slang}.
     */
    public static final List<Target> SURFACE = List.of(
            Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.SURFACE_META, Target.MOTION_VECTORS);

    /** {@code RTXDI_PackedDIReservoir} in RTXDI's {@code RtxdiTypes.h} */
    private static final int DI_RESERVOIR_BYTES = 24;
    /** {@code RTXDI_PackedPTReservoir} in RTXDI's {@code ReSTIRPTParameters.h} */
    private static final int PT_RESERVOIR_BYTES = 64;
    /** {@code rtxdi_reservoirs.slang} says what for. */
    private static final int RESERVOIR_ARRAYS = 2;
    /** RTXDI stores them in squares of pixels this wide, {@code RTXDI_RESERVOIR_BLOCK_SIZE}. */
    private static final int RESERVOIR_BLOCK_SIZE = 16;

    private final Gpu gpu;
    private final Map<Target, ImageSlot> images = new EnumMap<>(Target.class);
    /** What the previous frame wrote, empty for what isn't kept. */
    private final Map<Target, ImageSlot> previousImages = new EnumMap<>(Target.class);
    /** Which emissive block lights each pixel, {@code null} without emissive lights. */
    private @Nullable SunflowerBuffer diReservoirs;
    /** Paths of indirect light for each pixel, {@code null} without ReSTIR PT. */
    private @Nullable SunflowerBuffer ptReservoirs;
    private Target sceneLight = Target.EMISSIVE_DIFFUSE;
    private int width;
    private int height;
    private int generation;

    public FrameTargets(Gpu gpu) {
        this.gpu = gpu;
        for (Target target : Target.values()) {
            this.images.put(target, new ImageSlot(gpu, target.label, target.format));
            this.previousImages.put(target, new ImageSlot(gpu, target.label, target.format));
        }
    }

    /**
     * Readies the images for a frame, outside of its commands. Those that it doesn't need still have a binding in some
     * shaders and shrink to a texel. {@code FrameUniforms} tells the shaders what the previous ones hold.
     */
    public void beginFrame(FrameView view) {
        PictureSettings picture = view.picture();
        if (this.width != picture.tracedWidth() || this.height != picture.tracedHeight()) {
            this.releaseDiReservoirs();
            this.releasePtReservoirs();
            this.width = picture.tracedWidth();
            this.height = picture.tracedHeight();
            this.generation++;
        }

        for (Target target : Target.values()) {
            if (target.isKept(view)) {
                // The last frame's image becomes the previous one, and the one before that is written again.
                ImageSlot written = this.images.put(target, this.previousImages.get(target));
                this.previousImages.put(target, written);
                this.fit(written, target, true);
            } else {
                this.previousImages.get(target).release();
            }
            this.fit(this.images.get(target), target, target.isNeeded(view));
        }
        this.sceneLight = Target.SCENE_LIGHT.isNeeded(view) ? Target.SCENE_LIGHT : Target.EMISSIVE_DIFFUSE;

        if (!view.emissiveLights()) {
            this.releaseDiReservoirs();
        } else if (this.diReservoirs == null) {
            this.diReservoirs = this.makeReservoirs("emissive light reservoirs", DI_RESERVOIR_BYTES);
        }
        if (!view.restirPt()) {
            this.releasePtReservoirs();
        } else if (this.ptReservoirs == null) {
            this.ptReservoirs = this.makeReservoirs("path reservoirs", PT_RESERVOIR_BYTES);
        }
    }

    private SunflowerBuffer makeReservoirs(String label, int reservoirBytes) {
        long pixels = (long) Math.ceilDiv(this.width, RESERVOIR_BLOCK_SIZE) * RESERVOIR_BLOCK_SIZE
                * Math.ceilDiv(this.height, RESERVOIR_BLOCK_SIZE) * RESERVOIR_BLOCK_SIZE;
        return SunflowerBuffer.deviceLocal(this.gpu, label, pixels * RESERVOIR_ARRAYS * reservoirBytes,
                BufferUse.STORAGE);
    }

    private void fit(ImageSlot slot, Target target, boolean isNeeded) {
        if (isNeeded) {
            slot.fitVolume(target.texels(this.width), target.texels(this.height), target.depth);
        } else {
            // With a single slice, the view of a volume would be a 2D one.
            slot.fitVolume(1, 1, target.isVolume() ? 2 : 1);
        }
    }

    public SunflowerImage image(Target target) {
        return this.images.get(target).get();
    }

    /** What the previous frame wrote. For what isn't kept, this frame's fills the binding, which nothing reads. */
    public SunflowerImage previousImage(Target target) {
        ImageSlot previous = this.previousImages.get(target);
        return previous.isEmpty() ? this.image(target) : previous.get();
    }

    /**
     * The scene's linear light. The composite pass writes it and is the last to read {@link Target#EMISSIVE_DIFFUSE},
     * so it takes that image unless a debug view shows the one or compares the other to the previous frame's.
     */
    public SunflowerImage sceneLight() {
        return this.image(this.sceneLight);
    }

    public SunflowerBuffer diReservoirs() {
        return this.diReservoirs;
    }

    public SunflowerBuffer ptReservoirs() {
        return this.ptReservoirs;
    }

    public int width() {
        return this.width;
    }

    public int height() {
        return this.height;
    }

    /** How many times the images have been made for another size. */
    public int generation() {
        return this.generation;
    }

    public long imageBytes() {
        return this.slots().mapToLong(ImageSlot::sizeBytes).sum();
    }

    public long reservoirBytes() {
        return (this.diReservoirs == null ? 0 : this.diReservoirs.sizeBytes)
                + (this.ptReservoirs == null ? 0 : this.ptReservoirs.sizeBytes);
    }

    private Stream<ImageSlot> slots() {
        return Stream.concat(this.images.values().stream(), this.previousImages.values().stream());
    }

    private void releaseDiReservoirs() {
        if (this.diReservoirs != null) {
            this.diReservoirs.close();
            this.diReservoirs = null;
        }
    }

    private void releasePtReservoirs() {
        if (this.ptReservoirs != null) {
            this.ptReservoirs.close();
            this.ptReservoirs = null;
        }
    }

    public void release() {
        this.slots().forEach(ImageSlot::release);
        this.releaseDiReservoirs();
        this.releasePtReservoirs();
        this.width = 0;
        this.height = 0;
    }

    @Override
    public void close() {
        this.release();
    }
}
