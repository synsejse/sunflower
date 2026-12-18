package com.synsenetwork.sunflower.client.dlss;

import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * NVIDIA's DLSS Super Resolution through NGX: what the helpers of {@code nvsdk_ngx_helpers.h} and
 * {@code nvsdk_ngx_helpers_vk.h} in the DLSS SDK v310.9.16 put into the parameter map, by the names of
 * {@code nvsdk_ngx_defs.h}.
 */
public final class DlssLibrary {
    /** Linear light without an upper limit; we have motion vectors at the traced size, and reverse-Z depth. */
    private static final int FLAGS_IS_HDR = 1;
    private static final int FLAGS_MOTION_AT_RENDER_SIZE = 1 << 1;
    private static final int FLAGS_DEPTH_INVERTED = 1 << 3;
    /**
     * DLSS finds the exposure itself. Our light reaches it before exposure; the newest presets ignore an exposure
     * texture anyway.
     */
    private static final int FLAGS_AUTO_EXPOSURE = 1 << 6;
    /** {@code NVSDK_NGX_DLSS_Feature_Flags} */
    private static final int CREATE_FLAGS =
            FLAGS_IS_HDR | FLAGS_MOTION_AT_RENDER_SIZE | FLAGS_DEPTH_INVERTED | FLAGS_AUTO_EXPOSURE;
    /** The one GPU of the device. */
    private static final int NODE_MASK = 1;

    /** {@code NVSDK_NGX_PerfQuality_Value} */
    public enum Quality {
        PERFORMANCE(0),
        BALANCED(1),
        QUALITY(2),
        ULTRA_PERFORMANCE(3),
        /** The traced size is the picture's: DLSS only smooths the edges. */
        DLAA(5);

        final int value;

        Quality(int value) {
            this.value = value;
        }
    }

    /** The traced size that DLSS suggests for a picture size, and what it takes besides. */
    public record RenderSizes(int width, int height, int minWidth, int minHeight, int maxWidth, int maxHeight) {
    }

    /** What NGX keeps of one upscaler, and the map that its inputs go through. */
    public record Feature(MemorySegment handle, NgxParameters parameters) {
    }

    private final NgxLibrary library;
    private final Ngx ngx;

    private DlssLibrary(NgxLibrary library, Ngx ngx) {
        this.library = library;
        this.ngx = ngx;
    }

    /** @throws IllegalStateException with the reason if DLSS can't run here */
    public static DlssLibrary load(Ngx ngx) {
        return new DlssLibrary(ngx.require(NgxFeature.SUPER_RESOLUTION), ngx);
    }

    /**
     * What {@code NGX_DLSS_GET_OPTIMAL_SETTINGS} returns.
     *
     * @throws IllegalStateException if the DLSS library is too old to tell
     */
    public RenderSizes renderSizes(Quality quality, int pictureWidth, int pictureHeight) {
        NgxParameters capabilities = this.ngx.capabilities();
        MemorySegment callback = capabilities.getPointer("DLSSOptimalSettingsCallback");
        if (callback.equals(MemorySegment.NULL)) {
            throw new IllegalStateException("DLSS is too old to suggest a size");
        }

        capabilities.setUnsigned("Width", pictureWidth);
        capabilities.setUnsigned("Height", pictureHeight);
        capabilities.setInt("PerfQualityValue", quality.value);
        // Older DLSS libraries still read it.
        capabilities.setInt("RTXValue", 0);

        MethodHandle optimalSettings = Linker.nativeLinker().downcallHandle(callback,
                FunctionDescriptor.of(JAVA_INT, ADDRESS));
        try {
            int result = (int) optimalSettings.invokeExact(capabilities.segment);
            if (NgxLibrary.failed(result)) {
                throw new IllegalStateException("DLSS's optimal settings returned " + NgxLibrary.describe(result));
            }
        } catch (Throwable e) {
            throw NgxLibrary.failure("DLSSOptimalSettingsCallback", e);
        }

        int width = capabilities.getUnsigned("OutWidth").orElse(0);
        int height = capabilities.getUnsigned("OutHeight").orElse(0);
        return new RenderSizes(width, height,
                capabilities.getUnsigned("DLSS.Get.Dynamic.Min.Render.Width").orElse(width),
                capabilities.getUnsigned("DLSS.Get.Dynamic.Min.Render.Height").orElse(height),
                capabilities.getUnsigned("DLSS.Get.Dynamic.Max.Render.Width").orElse(width),
                capabilities.getUnsigned("DLSS.Get.Dynamic.Max.Render.Height").orElse(height));
    }

    /**
     * An upscaler from one size to another, as {@code NGX_VULKAN_CREATE_DLSS_EXT1} makes it.
     *
     * @param cb records what DLSS readies on the GPU, which has to run before the first {@link #evaluate}
     * @throws IllegalStateException with what NGX returned
     */
    public Feature create(VkDevice device, VkCommandBuffer cb, Quality quality, int tracedWidth, int tracedHeight,
                          int pictureWidth, int pictureHeight) {
        NgxParameters parameters = this.library.capabilityParameters();
        try {
            parameters.setUnsigned("CreationNodeMask", NODE_MASK);
            parameters.setUnsigned("VisibilityNodeMask", NODE_MASK);
            parameters.setUnsigned("Width", tracedWidth);
            parameters.setUnsigned("Height", tracedHeight);
            parameters.setUnsigned("OutWidth", pictureWidth);
            parameters.setUnsigned("OutHeight", pictureHeight);
            parameters.setInt("PerfQualityValue", quality.value);
            parameters.setInt("DLSS.Feature.Create.Flags", CREATE_FLAGS);
            parameters.setInt("DLSS.Enable.Output.Subrects", 0);
            MemorySegment handle = this.library.createFeature(device.address(), cb.address(),
                    NgxFeature.SUPER_RESOLUTION.id, parameters);
            return new Feature(handle, parameters);
        } catch (IllegalStateException e) {
            parameters.close();
            throw e;
        }
    }

    /**
     * Records the upscaling of one frame, as {@code NGX_VULKAN_EVALUATE_DLSS_EXT} does. The caller orders it after what
     * wrote the images and what reads the picture after it, as NGX says nothing of the stages it uses.
     *
     * @param color   linear light, as traced
     * @param depth   {@code R32_SFLOAT}: reverse-Z, of the same size
     * @param motion  where each pixel was in the last frame minus where it is, in UV and without the jitter
     * @param picture where the result goes, a storage image
     * @param jitterX how far the frame's picture is off where its pixels are, in traced pixels
     * @param resets  whether the frames before show something else
     */
    public void evaluate(Feature feature, VkCommandBuffer cb, SunflowerImage color, SunflowerImage depth,
                         SunflowerImage motion, SunflowerImage picture, float jitterX, float jitterY, boolean resets) {
        NgxParameters parameters = feature.parameters();
        try (Arena arena = Arena.ofConfined()) {
            parameters.setPointer("Color", this.resource(arena, color, false));
            parameters.setPointer("Output", this.resource(arena, picture, true));
            parameters.setPointer("Depth", this.resource(arena, depth, false));
            parameters.setPointer("MotionVectors", this.resource(arena, motion, false));
            parameters.setFloat("Jitter.Offset.X", jitterX);
            parameters.setFloat("Jitter.Offset.Y", jitterY);
            parameters.setInt("Reset", resets ? 1 : 0);
            // What turns the motion vectors into traced pixels.
            parameters.setFloat("MV.Scale.X", color.width);
            parameters.setFloat("MV.Scale.Y", color.height);
            parameters.setUnsigned("DLSS.Render.Subrect.Dimensions.Width", color.width);
            parameters.setUnsigned("DLSS.Render.Subrect.Dimensions.Height", color.height);
            parameters.setFloat("DLSS.Pre.Exposure", 1);
            parameters.setFloat("DLSS.Exposure.Scale", 1);
            this.library.evaluateFeature(cb.address(), feature.handle(), parameters);
        }
    }

    /** Doesn't wait for the GPU, so everything recorded with the feature has to be finished. */
    public void release(Feature feature) {
        try {
            this.library.releaseFeature(feature.handle());
        } finally {
            feature.parameters().close();
        }
    }

    private MemorySegment resource(Arena arena, SunflowerImage image, boolean writes) {
        return this.library.imageResource(arena, image.view, image.handle, image.format, image.width, image.height,
                writes);
    }
}
