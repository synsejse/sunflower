package com.synsenetwork.sunflower.client.vulkan;

/**
 * Snapshot of device-local VRAM usage and VMA allocations across all device-local Vulkan memory heaps.
 *
 * @param isFull whether the game uses more of the largest of them than it may, for which the driver has to move memory
 *               out of the way all the time
 */
public record VramStats(
        long usageBytes,
        long budgetBytes,
        long vmaAllocatedBytes,
        long vmaBlockBytes,
        long totalBytes,
        boolean osBudget,
        boolean isFull) {
}
