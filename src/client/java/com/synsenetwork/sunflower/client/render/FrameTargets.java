package com.synsenetwork.sunflower.client.render;

import com.synsenetwork.sunflower.client.vk.VkContext;
import com.synsenetwork.sunflower.client.vk.VkImageAlloc;
import org.lwjgl.vulkan.VK12;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The screen-sized images between the passes of a frame, all in {@code VK_IMAGE_LAYOUT_GENERAL}. Encodings that shaders
 * share are in {@code frame.slang}; normals, view depth and motion vectors are laid out as NVIDIA NRD expects them.
 */
final class FrameTargets implements AutoCloseable {
    /** Every image that only lives for one frame. */
    enum Target {
        /** sRGB texture times tint; alpha is the kind of surface, {@code KIND_*}. */
        ALBEDO("albedo", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** World-space shading normal and linear roughness, 0 in the sky. */
        NORMAL_ROUGHNESS("normal roughness", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** Linear depth, negative in front of the camera, {@code SKY_VIEW_Z} in the sky. */
        VIEW_Z("view depth", VK12.VK_FORMAT_R32_SFLOAT),
        /** Previous minus current UV, previous minus current view depth, and 1 on dynamic geometry. */
        MOTION_VECTORS("motion vectors", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** Octahedral geometric normal, sky light, block light. */
        SURFACE_META("surface meta", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** Light of the nearest translucent surface times its alpha, and that alpha. */
        TRANSLUCENT_ADD("translucent light", VK12.VK_FORMAT_R16G16B16A16_SFLOAT),
        /** How much of what lies behind the translucent surface comes through it. */
        TRANSLUCENT_MUL("translucent transmission", VK12.VK_FORMAT_R8G8B8A8_UNORM),
        /** 1 in the sun, 0 in shadow. */
        SUN_SHADOW("sun shadow", VK12.VK_FORMAT_R8_UNORM),
        /** Reverse-Z depth for {@code DepthWriter}, 0 in the sky. */
        DEPTH("depth", VK12.VK_FORMAT_R32_SFLOAT),
        /** What is shown instead of the colour while a debug view is on. */
        DEBUG("debug view", VK12.VK_FORMAT_R8G8B8A8_UNORM);

        private final String label;
        private final int format;

        Target(String label, int format) {
            this.label = label;
            this.format = format;
        }
    }

    private static final int USAGE = VK12.VK_IMAGE_USAGE_STORAGE_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
    private static final int SHOWN_USAGE = USAGE | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;

    private final VkContext ctx;
    private final Map<Target, VkImageAlloc> images = new EnumMap<>(Target.class);
    /** The finished frame without debug views. Frames take turns, so the previous one is still there to compare to. */
    private final VkImageAlloc[] colors = new VkImageAlloc[VkContext.FRAMES_IN_FLIGHT];
    private int width;
    private int height;
    private boolean closed;

    FrameTargets(VkContext ctx) {
        this.ctx = ctx;
    }

    /** Returns whether the images are new, so that none of them holds a previous frame. */
    boolean resize(int newWidth, int newHeight) {
        if (this.width == newWidth && this.height == newHeight) {
            return false;
        }

        this.closeImages();
        this.width = newWidth;
        this.height = newHeight;

        for (Target target : Target.values()) {
            this.images.put(target, new VkImageAlloc(this.ctx, target.label, target.format, newWidth, newHeight,
                    target == Target.DEBUG ? SHOWN_USAGE : USAGE));
        }
        for (int i = 0; i < this.colors.length; i++) {
            this.colors[i] = new VkImageAlloc(this.ctx, "traced colour " + i, VK12.VK_FORMAT_R8G8B8A8_UNORM,
                    newWidth, newHeight, SHOWN_USAGE);
        }
        return true;
    }

    VkImageAlloc image(Target target) {
        return this.images.get(target);
    }

    VkImageAlloc color(int frame) {
        return this.colors[frame];
    }

    VkImageAlloc previousColor(int frame) {
        return this.colors[(frame + this.colors.length - 1) % this.colors.length];
    }

    int width() {
        return this.width;
    }

    int height() {
        return this.height;
    }

    long sizeBytes() {
        return this.allocated().mapToLong(image -> image.sizeBytes).sum();
    }

    private Stream<VkImageAlloc> allocated() {
        return this.images.isEmpty()
                ? Stream.empty()
                : Stream.concat(this.images.values().stream(), Arrays.stream(this.colors));
    }

    private void closeImages() {
        this.allocated().forEach(VkImageAlloc::close);
        this.images.clear();
        this.width = 0;
        this.height = 0;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.closeImages();
    }
}
