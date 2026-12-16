package com.synsenetwork.sunflower.client.vulkan;

/** Snapshot of device-local VRAM usage and VMA allocations across all device-local Vulkan memory heaps. */
public record VramStats(
        long usageBytes,
        long budgetBytes,
        long vmaAllocatedBytes,
        long vmaBlockBytes,
        long totalBytes,
        boolean osBudget) {
}
