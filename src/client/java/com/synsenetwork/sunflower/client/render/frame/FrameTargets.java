package com.synsenetwork.sunflower.client.render.frame;

import com.synsenetwork.sunflower.client.config.DebugView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerBuffer;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.lwjgl.vulkan.VK12;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The images between the passes of a frame, as large as the traced picture or a fraction of it, all in
 * {@code VK_IMAGE_LAYOUT_GENERAL}, and the reservoirs.
 * Encodings that shaders share are in {@code frame.slang}; normals, view depth and motion vectors are laid out in
 * standard denoiser-ready conventions for later denoising and upscaling.
 */
public final class FrameTargets implements AutoCloseable {
    /** Every image that only lives for one frame, or for two in the case of {@link #KEPT}. */
    public enum Target {
        /** sRGB texture times tint; alpha is the kind of surface, {@code KIND_*}. */
        ALBEDO("albedo", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** World-space shading normal (geometric on plants for NRD) and linear roughness, 0 in the sky. */
        NORMAL_ROUGHNESS("normal roughness", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** Linear depth, negative in front of the camera, {@code SKY_VIEW_Z} in the sky. */
        VIEW_Z("view depth", VK12.VK_FORMAT_R32_SFLOAT),
        /**
         * Previous minus current UV, previous minus current view depth, and 1 on dynamic geometry or the kind of
         * foliage, see {@code encodeFoliage} in {@code foliage.slang}.
         */
        MOTION_VECTORS("motion vectors", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /**
         * Motion of the layer that shows most in the picture, from translucency_pass.slang. Previous minus current
         * UV, view depth for TAA, and the same dynamic marker as MOTION_VECTORS.
         */
        PICTURE_MOTION("picture motion", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** Octahedral geometric normal (shading on plants), sky light, block light. See swapPlantNormals in Slang. */
        SURFACE_META("surface meta", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** Where foliage starts its shadow ray, {@code packSunOffset} in {@code foliage.slang}. Undefined elsewhere. */
        FOLIAGE_SUN_OFFSET("foliage sun offset", VK12.VK_FORMAT_A2B10G10R10_UNORM_PACK32),
        /**
         * How far refraction has moved the surface from where the camera ray would have met it, or in the sky how much
         * it has turned the ray. Two half floats in the plane of the view or an octahedral direction, then the
         * full float distance to the water, 0 without any. See refraction.slang.
         */
        REFRACTION("refraction", VK12.VK_FORMAT_R32G32_UINT),
        /**
         * Light of all translucent surfaces, gamma-encoded, and how far away the nearest one is, 0 without one. The
         * G-buffer pass leaves 0 in alpha for no layer, a positive distance to request a layer search or
         * a single water hit with negative alpha, see {@code waterLayer} in {@code ray_traversal.slang}.
         */
        TRANSLUCENT_ADD("translucent light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** What they leave of the light in the air behind them, and of the gamma-encoded picture behind them. */
        TRANSLUCENT_MUL("translucent transmission", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** Light that the surface gives off by itself, linear RGB. */
        EMISSION("emission", VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32),
        /** How the surface answers light, {@code MaterialResponse} in {@code material_response.slang}. */
        MATERIAL("material", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /**
         * Whether nothing is between the surface and the sun, and how much of its light arrives per color channel,
         * {@code packSunVisibility} in {@code sun_visibility.slang}.
         */
        SUN_SHADOW("sun shadow", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** How far that shadow has to be blurred in blocks, for {@code FrameDenoisers}. */
        SUN_PENUMBRA("sun penumbra", VK12.VK_FORMAT_R16_SFLOAT),
        /** Light straight from emissive blocks, before it meets the surface's color, and the distance it came from. */
        EMISSIVE_DIFFUSE("emissive diffuse light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /**
         * Which emissive block lit one pixel of every square, and how much, {@code LightSample} in
         * {@code light_sample.slang}. The next frame compares itself to it.
         */
        LIGHT_SAMPLE("light sample", VK12.VK_FORMAT_R32G32B32A32_UINT, 3),
        /** How much of that light has come or gone since the previous frame, and how much there is or was. */
        LIGHT_CHANGE("light change", VK12.VK_FORMAT_R16G16_SFLOAT, 3),
        /**
         * How much of the past {@code FrameDenoisers} may keep, 1 where the light of emissive blocks is as it was. The
         * next frame adds to it.
         */
        LIGHT_CONFIDENCE("light confidence", VK12.VK_FORMAT_R8_UNORM, 12),
        /** Diffuse light before albedo, except direct sun, and how far away it comes from in blocks. */
        DIFFUSE("diffuse light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** Reflected radiance before specular reflectance, except direct sun, and the same distance. */
        SPECULAR("specular light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /**
         * Lightshafts or the End's beams, linear RGB, and 1. In the Nether the storm's gamma-encoded color instead,
         * and how much it lets through of what is behind.
         */
        VOLUMETRICS("volumetrics", VK12.VK_FORMAT_R16G16B16A16_SFLOAT, 2),
        /**
         * How much light from emissive blocks there is in the air, to the fourth power of how bright it looks.
         */
        LIGHT_FOG("colored light fog", VK12.VK_FORMAT_B10G11R11_UFLOAT_PACK32, 2),
        /** How many blocks the camera can see in each column of {@code air_grid.slang}. */
        AIR_REACH("reach of the air", VK12.VK_FORMAT_R32_SFLOAT, 8),
        /** That reach, widened by the columns next to each one. */
        AIR_VISIBILITY("air neighbourhood reach", VK12.VK_FORMAT_R32_SFLOAT, 8),
        /**
         * How much light of the sun, the moon, or the End reaches the air in each cell of {@code air_grid.slang}, and
         * how many frames that is the average of. The next frame adds to it.
         */
        AIR_SUNLIGHT("sunlight in the air", VK12.VK_FORMAT_R16G16B16A16_SFLOAT, 8, 64),
        /** The same for the light of emissive blocks, encoded like {@link #LIGHT_FOG}. */
        AIR_GLOW("glow in the air", VK12.VK_FORMAT_R16G16B16A16_SFLOAT, 8, 64),
        /**
         * The clouds before everything else, gamma-encoded and without the aurora's glow and blindness, and how much
         * they let through of what is behind. The next frame adds to them.
         */
        CLOUDS("clouds", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /**
         * How far away the first of them are, how many samples they are made of, and how much a surface hides of them,
         * {@code CloudRecord} in {@code cloud_history.slang}.
         */
        CLOUD_RECORD("cloud record", VK12.VK_FORMAT_R32_UINT),
        /**
         * The scene's linear light after temporal anti-aliasing, and how many frames it is made of. The next frame adds
         * to it.
         */
        ANTI_ALIASED("anti-aliased scene light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /**
         * Reverse-Z depth for {@code HdrOutput.show}, 0 in the sky. Only warp keeps the previous frame.
         */
        DEPTH("depth", VK12.VK_FORMAT_R32_SFLOAT),
        /** What is shown instead of the colour while a debug view is on. */
        DEBUG("debug view", VK12.VK_FORMAT_R8G8B8A8_UNORM);

        private final String label;
        private final int format;
        /** Screen pixels that one texel covers in each direction. */
        private final int divisor;
        /** Slices one behind the other, 1 for an image of the screen. */
        private final int depth;

        Target(String label, int format) {
            this(label, format, 1);
        }

        Target(String label, int format, int divisor) {
            this(label, format, divisor, 1);
        }

        Target(String label, int format, int divisor, int depth) {
            this.label = label;
            this.format = format;
            this.divisor = divisor;
            this.depth = depth;
        }

        /** Whether it is a volume, which shaders sample between its texels. */
        public boolean isVolume() {
            return this.depth > 1;
        }
    }

    /**
     * What passes after the G-buffer read of it, the first bindings of their own set, see
     * {@code gbuffer_surface.slang}.
     */
    public static final List<Target> SURFACE = List.of(
            Target.ALBEDO, Target.NORMAL_ROUGHNESS, Target.VIEW_Z, Target.SURFACE_META, Target.MOTION_VECTORS);

    /** What the next frame reads once more. There are two of each, which take turns. */
    private static final Set<Target> KEPT = EnumSet.of(
            Target.LIGHT_SAMPLE, Target.LIGHT_CONFIDENCE, Target.AIR_SUNLIGHT, Target.AIR_GLOW, Target.CLOUDS,
            Target.CLOUD_RECORD, Target.ANTI_ALIASED, Target.DEPTH);

    private static final Set<Target> CLOUD_TARGETS = EnumSet.of(Target.CLOUDS, Target.CLOUD_RECORD);
    private static final Set<Target> AIR_TARGETS = EnumSet.of(Target.AIR_REACH, Target.AIR_VISIBILITY,
            Target.AIR_SUNLIGHT);
    private static final Set<Target> OPTIONAL = EnumSet.of(Target.REFRACTION, Target.SUN_PENUMBRA, Target.DIFFUSE,
            Target.SPECULAR, Target.LIGHT_SAMPLE, Target.LIGHT_CHANGE, Target.LIGHT_CONFIDENCE, Target.AIR_GLOW);
    private static final Set<Target> AIR_OUTPUTS = EnumSet.of(Target.VOLUMETRICS, Target.LIGHT_FOG);

    /** {@code PackedReservoir} in {@code di_reservoir.slang} */
    private static final int RESERVOIR_BYTES = 20;
    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;

    private final SunflowerVulkanContext ctx;
    private final Set<Target> active = EnumSet.noneOf(Target.class);
    private final Map<Target, SunflowerImage> images = new EnumMap<>(Target.class);
    /** Those of {@link #KEPT} that the previous frame wrote. */
    private final Map<Target, SunflowerImage> previousImages = new EnumMap<>(Target.class);
    /**
     * The scene's linear light of this frame and of the previous one. The first is null while that light is in
     * the image of {@link Target#EMISSIVE_DIFFUSE}, and the second is one texel unless the motion reprojection
     * view reads it, for which the two take turns.
     */
    private final SunflowerImage[] colors = new SunflowerImage[2];
    /** Which emissive block lights each pixel, also in turns. */
    private final SunflowerBuffer[] reservoirs = new SunflowerBuffer[SunflowerVulkanContext.FRAMES_IN_FLIGHT];
    private int width;
    private int height;
    /** Whether AIR_OUTPUTS were last made for a frame with volumetrics, which prepareLighting compares. */
    private boolean volumetrics;
    private boolean reprojection;
    private boolean debug;
    private int generation;
    private boolean closed;

    public FrameTargets(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
    }

    /**
     * Readies the images for a frame. Those that only a setting or a debug view reads exist only under it.
     *
     * @return whether the images are new, so that none of them holds a previous frame
     */
    public boolean beginFrame(int newWidth, int newHeight, DebugView view, boolean taa, boolean warp) {
        boolean resized = this.width != newWidth || this.height != newHeight;
        if (resized) {
            this.release();
            this.allocate(newWidth, newHeight);
        } else {
            this.previousImages.replaceAll(this.images::put);
        }

        // Only frame warp reads the previous depth. What is shown now becomes that when warp goes on.
        boolean keepsDepth = this.previousImages.containsKey(Target.DEPTH);
        if (warp && !keepsDepth) {
            SunflowerImage shown = this.images.put(Target.DEPTH, this.create(Target.DEPTH, Target.DEPTH.label));
            this.previousImages.put(Target.DEPTH, shown);
        } else if (!warp && keepsDepth) {
            this.previousImages.remove(Target.DEPTH).close();
        }

        boolean antiAliases = this.images.containsKey(Target.ANTI_ALIASED);
        if (taa && !antiAliases) {
            this.images.put(Target.ANTI_ALIASED, this.create(Target.ANTI_ALIASED, Target.ANTI_ALIASED.label));
            this.previousImages.put(Target.ANTI_ALIASED,
                    this.create(Target.ANTI_ALIASED, "previous " + Target.ANTI_ALIASED.label));
        } else if (!taa && antiAliases) {
            this.images.remove(Target.ANTI_ALIASED).close();
            this.previousImages.remove(Target.ANTI_ALIASED).close();
        }

        boolean needsDebug = view != DebugView.NONE;
        if (resized || this.debug != needsDebug) {
            SunflowerImage old = this.images.put(Target.DEBUG,
                    needsDebug ? this.create(Target.DEBUG, Target.DEBUG.label) : this.placeholder(Target.DEBUG));
            if (old != null) {
                old.close();
            }
            this.debug = needsDebug;
        }

        // Composite is the last to read the emissive diffuse light, so the scene's light takes its image. The
        // view of that light still shows it, and so does the reprojection view, which also keeps a frame.
        boolean needsPreviousColor = view == DebugView.MOTION_REPROJECTION;
        boolean needsOwnColor = needsPreviousColor || view == DebugView.RESTIR_DI;
        if (needsOwnColor && this.colors[0] == null) {
            this.colors[0] = this.create(Target.EMISSIVE_DIFFUSE, "scene light");
        } else if (!needsOwnColor && this.colors[0] != null) {
            this.colors[0].close();
            this.colors[0] = null;
        }

        boolean historyChanged = this.reprojection != needsPreviousColor;
        if (resized || historyChanged) {
            if (!resized) {
                this.colors[1].close();
            }
            this.reprojection = needsPreviousColor;
            this.colors[1] = new SunflowerImage(this.ctx, "previous scene light", Target.EMISSIVE_DIFFUSE.format,
                    needsPreviousColor ? newWidth : 1, needsPreviousColor ? newHeight : 1, USAGE);
        }

        return resized || historyChanged;
    }

    /** Smallest image of the right dimension for a binding that goes unread this frame. */
    private SunflowerImage placeholder(Target target) {
        if (target.isVolume()) {
            // SunflowerImage makes a 2D view for depth 1.
            return SunflowerImage.volume(this.ctx, "unused " + target.label, target.format, 1, 1, 2, USAGE);
        }
        return new SunflowerImage(this.ctx, "unused " + target.label, target.format, 1, 1, USAGE);
    }

    private void allocate(int newWidth, int newHeight) {
        this.width = newWidth;
        this.height = newHeight;
        this.generation++;

        for (Target target : Target.values()) {
            if (target == Target.DEBUG || target == Target.ANTI_ALIASED || OPTIONAL.contains(target)
                    || CLOUD_TARGETS.contains(target) || AIR_TARGETS.contains(target) || AIR_OUTPUTS.contains(target)) {
                continue;
            }

            this.images.put(target, this.create(target, target.label));
            if (KEPT.contains(target) && target != Target.DEPTH) {
                this.previousImages.put(target, this.create(target, "previous " + target.label));
            }
        }
    }

    /** FrameUniforms gates history on consecutive active frames, including after a dimension change. */
    public void prepareLighting(FrameView view) {
        this.prepareOptional(Target.REFRACTION, view.waterWaves());
        this.prepareOptional(Target.SUN_PENUMBRA, view.softSunShadow());
        this.prepareOptional(Target.DIFFUSE, view.diffuseLight());
        this.prepareOptional(Target.SPECULAR, view.specularLight());
        this.prepareOptional(Target.LIGHT_SAMPLE, view.emissiveLights());
        this.prepareOptional(Target.LIGHT_CHANGE, view.lightChanges());
        this.prepareOptional(Target.LIGHT_CONFIDENCE, view.lightChanges());
        this.prepareOptional(Target.AIR_GLOW, view.coloredLightFog());

        if (view.clouds() != this.previousImages.containsKey(Target.CLOUD_RECORD)
                || !this.images.containsKey(Target.CLOUDS)) {
            this.prepareGroup(CLOUD_TARGETS, view.clouds());
        }
        if (view.airGrid() != this.previousImages.containsKey(Target.AIR_SUNLIGHT)
                || !this.images.containsKey(Target.AIR_SUNLIGHT)) {
            this.prepareGroup(AIR_TARGETS, view.airGrid());
        }
        if (view.volumetrics() != this.volumetrics || !this.images.containsKey(Target.VOLUMETRICS)) {
            this.prepareGroup(AIR_OUTPUTS, view.volumetrics());
            this.volumetrics = view.volumetrics();
        }
        if (view.emissiveLights() == (this.reservoirs[0] != null)) {
            return;
        }

        for (int i = 0; i < this.reservoirs.length; i++) {
            if (view.emissiveLights()) {
                this.reservoirs[i] = SunflowerBuffer.deviceLocal(this.ctx, "reservoirs " + i,
                        (long) this.width * this.height * RESERVOIR_BYTES, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            } else {
                this.reservoirs[i].close();
                this.reservoirs[i] = null;
            }
        }
    }

    private void prepareOptional(Target target, boolean enabled) {
        boolean changed = enabled ? this.active.add(target) : this.active.remove(target);
        if (changed || !this.images.containsKey(target)) {
            this.prepare(target, enabled);
        }
    }

    private void prepareGroup(Set<Target> group, boolean enabled) {
        for (Target target : group) {
            this.prepare(target, enabled);
        }
    }

    private void prepare(Target target, boolean enabled) {
        SunflowerImage image = this.images.remove(target);
        SunflowerImage previous = this.previousImages.remove(target);
        if (image != null) {
            image.close();
        }
        if (previous != null) {
            previous.close();
        }

        if (enabled) {
            this.images.put(target, this.create(target, target.label));
            if (KEPT.contains(target)) {
                this.previousImages.put(target, this.create(target, "previous " + target.label));
            }
        } else if (target != Target.AIR_REACH && target != Target.AIR_VISIBILITY) {
            this.images.put(target, this.placeholder(target));
        }
    }

    public SunflowerImage image(Target target) {
        return this.images.get(target);
    }

    /** What the previous frame wrote to one of {@link #KEPT}. */
    public SunflowerImage previousImage(Target target) {
        // An inactive pass can still have a history binding. Its current placeholder is equally unused.
        return this.previousImages.getOrDefault(target, this.images.get(target));
    }

    public SunflowerImage color(int frame) {
        return this.colors[0] == null ? this.image(Target.EMISSIVE_DIFFUSE)
                : this.colors[this.reprojection ? frame % 2 : 0];
    }

    public SunflowerImage previousColor(int frame) {
        return this.colors[this.reprojection ? 1 - frame % 2 : 1];
    }

    public SunflowerBuffer reservoirs(int frame) {
        return this.reservoirs[frame];
    }

    public SunflowerBuffer previousReservoirs(int frame) {
        return this.reservoirs[(frame + this.reservoirs.length - 1) % this.reservoirs.length];
    }

    public int width() {
        return this.width;
    }

    public int height() {
        return this.height;
    }

    /** How many times the images have been made anew. */
    public int generation() {
        return this.generation;
    }

    public long imageBytes() {
        return this.allocated().mapToLong(image -> image.sizeBytes).sum();
    }

    public long reservoirBytes() {
        return this.reservoirs[0] == null ? 0 : this.reservoirs[0].sizeBytes * this.reservoirs.length;
    }

    private Stream<SunflowerImage> allocated() {
        return this.images.isEmpty()
                ? Stream.empty()
                : Stream.of(this.images.values().stream(), this.previousImages.values().stream(),
                        Stream.of(this.colors).filter(Objects::nonNull)).flatMap(stream -> stream);
    }

    private SunflowerImage create(Target target, String label) {
        int imageWidth = Math.ceilDiv(this.width, target.divisor);
        int imageHeight = Math.ceilDiv(this.height, target.divisor);
        return target.isVolume()
                ? SunflowerImage.volume(
                        this.ctx, label, target.format, imageWidth, imageHeight, target.depth, USAGE)
                : new SunflowerImage(this.ctx, label, target.format, imageWidth, imageHeight, USAGE);
    }

    public void release() {
        if (this.images.isEmpty()) {
            return;
        }

        this.allocated().forEach(SunflowerImage::close);
        this.active.clear();
        this.images.clear();
        this.previousImages.clear();
        this.colors[0] = null;
        this.colors[1] = null;
        for (int i = 0; i < this.reservoirs.length; i++) {
            if (this.reservoirs[i] != null) {
                this.reservoirs[i].close();
                this.reservoirs[i] = null;
            }
        }
        this.width = 0;
        this.height = 0;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.release();
    }
}
