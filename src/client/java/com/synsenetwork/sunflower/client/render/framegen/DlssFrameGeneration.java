package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.client.dlss.DlssFrameGenerationLibrary;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.gpu.Gpu;
import com.synsenetwork.sunflower.client.gpu.GpuCommands;
import com.synsenetwork.sunflower.client.gpu.PixelFormat;
import com.synsenetwork.sunflower.client.gpu.memory.SunflowerImage;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTSwapchainColorspace;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.LongBuffer;

/**
 * NVIDIA's DLSS Frame Generation, on devices that were created with {@code RayTracingFeatures.DLSS}, driven through NGX
 * as the DLSS-FG guide describes for applications that present the pictures themselves. It needs an RTX 40 or newer.
 * Pictures at more than one point between two frames take an RTX 50.
 */
final class DlssFrameGeneration implements FrameGeneration {
    /** Flips the y axis of clip space, as NGX takes row 0 of an image for the top one and ours is the bottom one. */
    private static final Matrix4f FLIP_Y = new Matrix4f().scaling(1, -1, 1);

    private final Gpu gpu;
    private final DlssFrameGenerationLibrary library;

    private DlssFrameGeneration(Gpu gpu, DlssFrameGenerationLibrary library) {
        this.gpu = gpu;
        this.library = library;
    }

    /** @throws IllegalStateException if the GPU, the driver or the files can't run DLSS frame generation */
    static DlssFrameGeneration load(Gpu gpu, Ngx ngx) {
        return new DlssFrameGeneration(gpu, DlssFrameGenerationLibrary.load(ngx));
    }

    @Override
    public int maxPictures() {
        return this.library.maxFramesBetween();
    }

    @Override
    public Context createContext(int pictureWidth, int pictureHeight, SunflowerImage worldPicture) {
        // The command buffer has to be ended and submitted even if NGX fails.
        DlssFrameGenerationLibrary.Feature[] created = new DlssFrameGenerationLibrary.Feature[1];
        IllegalStateException[] failure = new IllegalStateException[1];
        this.gpu.record(commands -> {
            try {
                created[0] = this.library.create(this.gpu.vkDevice(), commands, pictureWidth, pictureHeight,
                        worldPicture.format);
            } catch (IllegalStateException e) {
                failure[0] = e;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }

        DlssFrameGenerationLibrary.Feature feature = created[0];
        return new Context() {
            /** {@code null} until the first frame, and after a reset. */
            private @Nullable CameraView previousView;

            @Override
            public void record(GpuCommands commands, Frame frame) {
                // Its guide rules out light that is linear or brighter than 1.
                if (frame.colorSpace() == EXTSwapchainColorspace.VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT) {
                    throw new IllegalStateException("The display takes HDR as scRGB, not as HDR10");
                }

                DlssFrameGeneration outer = DlssFrameGeneration.this;
                CameraView before = frame.resets() ? null : this.previousView;
                DlssFrameGenerationLibrary.Camera camera =
                        outer.camera(frame.view(), before, frame.anchor(), frame.between());
                long finishedView = outer.viewOf(frame.finishedPicture(), worldPicture.format);
                // Before NGX can fail. The GPU still finishes the frame with it.
                outer.gpu.queueForDestroy(() -> VK14.vkDestroyImageView(outer.gpu.vkDevice(), finishedView, null));

                outer.library.evaluate(feature, commands, frame.finishedPicture(), finishedView, worldPicture,
                        frame.depth(), frame.motion(), frame.between(), camera, frame.number(), frame.index(),
                        frame.count(), frame.resets());

                if (frame.index() == frame.count()) {
                    this.previousView = frame.view();
                }
            }

            @Override
            public void destroy() {
                DlssFrameGeneration.this.library.release(feature);
            }
        };
    }

    /**
     * NGX wants an image view of the finished frame, whose image vanilla or {@code HdrOutput} may replace at any time.
     * One per frame, gone once the frame is.
     */
    private long viewOf(long image, PixelFormat format) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(image)
                    .viewType(VK14.VK_IMAGE_VIEW_TYPE_2D)
                    .format(format.vulkan);
            viewInfo.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

            LongBuffer pView = stack.mallocLong(1);
            this.gpu.check(VK14.vkCreateImageView(this.gpu.vkDevice(), viewInfo, null, pView),
                    "Failed to create a view of the main target for DLSS");
            return pView.get(0);
        }
    }

    /**
     * Our view as NGX takes it, with the y axis flipped throughout, as for NRD in {@code CameraView.viewToNrdClip}.
     * Its up direction is thus our down, as with FSR's camera.
     *
     * @param before the last frame's view, or {@code null} if there is none to move from
     */
    private DlssFrameGenerationLibrary.Camera camera(CameraView view, @Nullable CameraView before, Vec3 anchor,
                                                     SunflowerImage picture) {
        Matrix4f worldToView = view.worldToView(anchor);
        Vector3f right = worldToView.getRow(0, new Vector3f());
        Vector3f down = worldToView.getRow(1, new Vector3f()).negate();
        Vector3f position = view.camera().subtract(anchor).toVector3f().add(view.eye());

        Matrix4f viewToClip = view.worldToClip().mul(view.viewToWorld(), new Matrix4f());
        CameraView.Lens lens = view.lens();

        // Both views count positions from their own camera: move the old one's to this one's.
        Matrix4f clipToPreviousClip = new Matrix4f();
        if (before != null) {
            Vector3f moved = view.camera().subtract(before.camera()).toVector3f();
            clipToPreviousClip.set(before.worldToClip())
                    .translate(moved)
                    .mul(view.clipToWorld());
            clipToPreviousClip.set(new Matrix4f(FLIP_Y).mul(clipToPreviousClip).mul(FLIP_Y));
        }

        // Flipped on both sides, so that the view space's y axis is the up given here too.
        Matrix4f flippedViewToClip = new Matrix4f(FLIP_Y).mul(viewToClip).mul(FLIP_Y);
        return new DlssFrameGenerationLibrary.Camera(position, down, right, view.forward(), lens.nearDistance(),
                lens.farDistance(), lens.verticalAngle(), (float) picture.width / picture.height, flippedViewToClip,
                clipToPreviousClip);
    }
}
