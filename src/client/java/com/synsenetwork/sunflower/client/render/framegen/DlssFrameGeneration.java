package com.synsenetwork.sunflower.client.render.framegen;

import com.synsenetwork.sunflower.client.dlss.DlssFrameGenerationLibrary;
import com.synsenetwork.sunflower.client.dlss.Ngx;
import com.synsenetwork.sunflower.client.render.frame.CameraView;
import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import com.synsenetwork.sunflower.client.vulkan.memory.SunflowerImage;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.LongBuffer;

/**
 * NVIDIA's DLSS Frame Generation, on devices that were created with {@code RayTracingFeatures.DLSS}, driven through NGX
 * as the DLSS-FG guide describes for applications that present the pictures themselves. It needs an RTX 40 or newer.
 * An experiment that has never run: see {@code DlssFrameGenerationLibrary} and {@code docs/limitations.md}.
 */
final class DlssFrameGeneration implements FrameGeneration {
    /** That of vanilla's main target, which {@code FrameGenerator} gives the other pictures too. */
    private static final int PICTURE_FORMAT = VK14.VK_FORMAT_R8G8B8A8_UNORM;
    /** Flips the y axis of clip space, as NGX takes row 0 of an image for the top one and ours is the bottom one. */
    private static final Matrix4f FLIP_Y = new Matrix4f().scaling(1, -1, 1);

    private final SunflowerVulkanContext ctx;
    private final DlssFrameGenerationLibrary library;

    private DlssFrameGeneration(SunflowerVulkanContext ctx, DlssFrameGenerationLibrary library) {
        this.ctx = ctx;
        this.library = library;
    }

    /** @throws IllegalStateException if the GPU, the driver or the files can't run DLSS frame generation */
    static DlssFrameGeneration load(SunflowerVulkanContext ctx, Ngx ngx) {
        return new DlssFrameGeneration(ctx, DlssFrameGenerationLibrary.load(ngx));
    }

    @Override
    public Context createContext(int pictureWidth, int pictureHeight, SunflowerImage worldPicture) {
        // The command buffer has to be ended and submitted even if NGX fails.
        DlssFrameGenerationLibrary.Feature[] created = new DlssFrameGenerationLibrary.Feature[1];
        IllegalStateException[] failure = new IllegalStateException[1];
        this.ctx.runTransient(cb -> {
            try {
                created[0] = this.library.create(this.ctx.vkDevice(), cb, pictureWidth, pictureHeight,
                        PICTURE_FORMAT);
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
            public void record(VkCommandBuffer cb, Frame frame) {
                var outer = DlssFrameGeneration.this;
                CameraView before = frame.resets() ? null : this.previousView;
                var camera = outer.camera(frame.view(), before, frame.anchor(), frame.between());
                long finishedView = outer.viewOf(frame.finishedPicture());

                // NGX orders its commands after nothing of ours, and says nothing of the stages they run in.
                outer.ctx.barriers.aroundVendorCommands(cb);
                outer.library.evaluate(feature, cb, frame.finishedPicture(), finishedView, worldPicture,
                        frame.depth(), frame.motion(), frame.between(), camera, frame.number(), frame.resets());
                outer.ctx.barriers.aroundVendorCommands(cb);

                outer.ctx.queueForDestroy(() -> VK14.vkDestroyImageView(outer.ctx.vkDevice(), finishedView, null));
                this.previousView = frame.view();
            }

            @Override
            public void destroy() {
                DlssFrameGeneration.this.library.release(feature);
            }
        };
    }

    /**
     * NGX wants an image view of vanilla's main target, which vanilla may replace at any time. One per frame, gone once
     * the frame is.
     */
    private long viewOf(long image) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(image)
                    .viewType(VK14.VK_IMAGE_VIEW_TYPE_2D)
                    .format(PICTURE_FORMAT);
            viewInfo.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

            LongBuffer pView = stack.mallocLong(1);
            this.ctx.check(VK14.vkCreateImageView(this.ctx.vkDevice(), viewInfo, null, pView),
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

        // Vanilla's reverse-Z projection: depth is near * (far - z) / ((far - near) * z).
        Matrix4f viewToClip = view.worldToClip().mul(view.viewToWorld(), new Matrix4f());
        float nearDistance = viewToClip.m32() / (viewToClip.m22() + 1);
        float farDistance = viewToClip.m32() / viewToClip.m22();
        float verticalAngle = 2 * (float) Math.atan(1 / viewToClip.m11());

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
        return new DlssFrameGenerationLibrary.Camera(position, down, right, view.forward(), nearDistance,
                farDistance, verticalAngle, (float) picture.width / picture.height, flippedViewToClip,
                clipToPreviousClip);
    }
}
