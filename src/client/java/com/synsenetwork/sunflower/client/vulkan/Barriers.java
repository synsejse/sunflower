package com.synsenetwork.sunflower.client.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK14;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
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

    /** From dispatches that write vertices to the builds around these. */
    public void computeToBuild(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                VK14.VK_ACCESS_2_SHADER_READ_BIT);
    }

    /** From BLAS builds to later commands that read them: queries about their size and the build of the TLAS. */
    public void buildToBuild(VkCommandBuffer cb) {
        this.record(cb,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_READ_BIT_KHR);
    }

    /** From builds, and dispatches that prepare the frame, to those that trace rays. */
    public void sceneToTracing(VkCommandBuffer cb) {
        this.record(cb,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR
                        | VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_WRITE_BIT_KHR
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                KHRSynchronization2.VK_ACCESS_2_ACCELERATION_STRUCTURE_READ_BIT_KHR
                        | VK14.VK_ACCESS_2_UNIFORM_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_READ_BIT
                        | VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT);
    }

    /** From dispatches to copies and fragment shaders that read their images. */
    public void computeToOutput(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                VK14.VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COPY_BIT | VK14.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                VK14.VK_ACCESS_2_TRANSFER_READ_BIT | VK14.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
    }

    /** From a copy to the colour target and a draw to the depth target to draws on top of both. */
    public void outputToOverlay(VkCommandBuffer cb) {
        this.record(cb,
                VK14.VK_PIPELINE_STAGE_2_COPY_BIT
                        | VK14.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK14.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                VK14.VK_ACCESS_2_TRANSFER_WRITE_BIT
                        | VK14.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK14.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                        | VK14.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK14.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                VK14.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                        | VK14.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                        | VK14.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                        | VK14.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
    }

    private void record(VkCommandBuffer cb, long fromStages, long fromAccess, long toStages, long toAccess) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var barrier = VkMemoryBarrier2.calloc(1, stack).sType$Default()
                    .srcStageMask(fromStages)
                    .srcAccessMask(fromAccess)
                    .dstStageMask(toStages)
                    .dstAccessMask(toAccess);
            VK14.vkCmdPipelineBarrier2(cb,
                    VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barrier));
        }
    }
}
