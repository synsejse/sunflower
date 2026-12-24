package com.synsenetwork.sunflower.client.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkMemoryBarrier2;

/**
 * The memory barriers within a frame, each named after the work it keeps apart, so that the GPU waits for and flushes
 * nothing else.
 *
 * <p>Vertices, indices and instances are {@code SHADER_READ} to a build; everything else about a build (including
 * acceleration structure copies and size queries) uses the acceleration-structure stage and accesses.
 */
public final class Barriers {
    /** Between everything and everything else, like vanilla's. For where our commands meet those of others. */
    public void full(VkCommandBuffer cb) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanCommandEncoder.memoryBarrier(cb, stack);
        }
    }

    /**
     * Before and after the commands that a vendor's library records into ours. None tells which stages its commands
     * run in: NVIDIA's NGX orders them after nothing, and AMD's FSR 3.1 leaves its pictures at the compute stage.
     * Leaves the layouts alone.
     */
    public void aroundVendorCommands(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT,
                VK14.VK_ACCESS_2_MEMORY_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT,
                VK14.VK_ACCESS_2_MEMORY_READ_BIT | VK14.VK_ACCESS_2_MEMORY_WRITE_BIT);
    }

    /** From dispatches to later ones that read or overwrite their images and storage buffers. */
    public void computeToCompute(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
    }

    /** From clearing a buffer to dispatches that use it. */
    public void clearToCompute(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_CLEAR_BIT,
                VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_READ_BIT | VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
    }

    /** From dispatches that write a buffer to a copy of it. */
    public void computeToCopy(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COPY_BIT,
                VK14.VK_ACCESS_2_TRANSFER_READ_BIT);
    }

    /** From a copy of a buffer to the dispatches that write it next. */
    public void copyToCompute(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COPY_BIT,
                VK14.VK_ACCESS_2_TRANSFER_READ_BIT,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
    }

    /** From dispatches that write vertices to the builds around these. */
    public void computeToBuild(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                VK14.VK_ACCESS_2_SHADER_READ_BIT);
    }

    /** From copies of uploaded vertices to the builds that read them, and to the rays that read them at hits. */
    public void copyToBuild(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COPY_BIT,
                VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR
                        | VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_READ_BIT);
    }

    /** Orders scratch reuse, queries of BLAS sizes and the TLAS build after the BLAS builds. */
    public void buildToBuild(VkCommandBuffer cb) {
        this.record(cb,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_WRITE_BIT_KHR);
    }

    /** From builds, and dispatches and draws that prepare the frame, to the dispatches that trace rays. */
    public void sceneToTracing(VkCommandBuffer cb) {
        this.record(cb,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR
                        | VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT | VK14.VK_PIPELINE_STAGE_2_COPY_BIT
                        | VK14.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_WRITE_BIT_KHR
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT | VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT
                        | VK14.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_READ_BIT_KHR
                        | VK14.VK_ACCESS_2_UNIFORM_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
    }

    /** Display mapping samples the exposed picture or the backdrop together with reverse-Z depth. */
    public void computeToOutput(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
    }

    public void computeToBlit(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_BLIT_BIT, VK14.VK_ACCESS_2_TRANSFER_READ_BIT);
    }

    /** The selection outline reads the finished picture and depth. */
    public void outputToOverlay(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                        | VK14.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK14.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                VK14.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                        | VK14.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                        | VK14.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK14.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                VK14.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                        | VK14.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                        | VK14.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                        | VK14.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
    }

    /** HDR encoding reads the main target before the hands draw on it. The generator reads the result later. */
    public void encodingToOverlay(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK14.VK_ACCESS_2_NONE,
                VK14.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, VK14.VK_ACCESS_2_NONE);
    }

    /** From a copy out of the colour target to draws on top of it, whose fragment shaders may read the copy. */
    public void copyToOverlay(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COPY_BIT,
                VK14.VK_ACCESS_2_TRANSFER_READ_BIT | VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT | VK14.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                VK14.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                        | VK14.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                        | VK14.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT);
    }

    /**
     * Readies a swapchain image that was just acquired for the blit that fills it. Its old content is given up. The
     * submission has to wait for the image's semaphore with all of its stages.
     */
    public void acquiredToBlit(VkCommandBuffer cb, long swapchainImage) {
        this.recordLayout(cb, swapchainImage,
                VK14.VK_PIPELINE_STAGE_2_BLIT_BIT, VK14.VK_ACCESS_2_NONE, VK14.VK_IMAGE_LAYOUT_UNDEFINED,
                VK14.VK_PIPELINE_STAGE_2_BLIT_BIT, VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                VK14.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    }

    /** From the blit that fills a swapchain image to presenting it, which waits for a semaphore instead of a stage. */
    public void blitToPresent(VkCommandBuffer cb, long swapchainImage) {
        this.recordLayout(cb, swapchainImage,
                VK14.VK_PIPELINE_STAGE_2_BLIT_BIT, VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                VK14.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK14.VK_PIPELINE_STAGE_2_NONE, VK14.VK_ACCESS_2_NONE, KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
    }

    private void recordLayout(VkCommandBuffer cb, long image, long fromStages, long fromAccess, int fromLayout,
                              long toStages, long toAccess, int toLayout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier2.Buffer barrier = VkImageMemoryBarrier2.calloc(1, stack).sType$Default()
                    .srcStageMask(fromStages)
                    .srcAccessMask(fromAccess)
                    .dstStageMask(toStages)
                    .dstAccessMask(toAccess)
                    .oldLayout(fromLayout)
                    .newLayout(toLayout)
                    .srcQueueFamilyIndex(VK14.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK14.VK_QUEUE_FAMILY_IGNORED)
                    .image(image);
            barrier.subresourceRange().set(VK14.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

            VK14.vkCmdPipelineBarrier2(cb,
                    VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barrier));
        }
    }

    private void record(VkCommandBuffer cb, long fromStages, long fromAccess, long toStages, long toAccess) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier2.Buffer barrier = VkMemoryBarrier2.calloc(1, stack).sType$Default()
                    .srcStageMask(fromStages)
                    .srcAccessMask(fromAccess)
                    .dstStageMask(toStages)
                    .dstAccessMask(toAccess);
            VK14.vkCmdPipelineBarrier2(cb,
                    VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barrier));
        }
    }
}
