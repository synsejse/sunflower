package com.synsenetwork.sunflower.client.vulkan;

/** Snapshot of device-local VRAM usage and VMA allocations across all device-local Vulkan memory heaps. */
public record VramStats(
        long usageBytes,
        long budgetBytes,
        long vmaAllocatedBytes,
        long vmaBlockBytes,
        long totalBytes,
        boolean osBudget) {
    /** Whether the game uses more than it may, for which the driver has to move memory out of the way all the time. */
    public boolean isFull() {
        return this.osBudget && this.usageBytes > this.budgetBytes;
    }
}
