package com.synsenetwork.sunflower.client.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.mixin.FrontendGpuDeviceAccessor;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import java.util.function.Consumer;

/** Vanilla's Vulkan device, with what Sunflower needs on top of it. Render thread only. */
public final class VkContext {
    /** Submissions the CPU may be ahead of the GPU; per-frame resources come in this many copies. */
    public static final int FRAMES_IN_FLIGHT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT;

    private final VulkanDevice device;
    private final int scratchAlignment;

    public VkContext() {
        this.device = (VulkanDevice) ((FrontendGpuDeviceAccessor) RenderSystem.getDevice()).sunflower$backend();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var accelerationStructures = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
            var properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                    .pNext(accelerationStructures.address());
            VK12.vkGetPhysicalDeviceProperties2(this.vkDevice().getPhysicalDevice(), properties);

            this.scratchAlignment = accelerationStructures.minAccelerationStructureScratchOffsetAlignment();
            Sunflower.LOGGER.info("Ray tracing on {}: up to {} instances and {} primitives, scratch alignment {}",
                    properties.properties().deviceNameString(),
                    Long.toUnsignedString(accelerationStructures.maxInstanceCount()),
                    Long.toUnsignedString(accelerationStructures.maxPrimitiveCount()),
                    this.scratchAlignment);
        }
    }

    public VkDevice vkDevice() {
        return this.device.vkDevice();
    }

    public long vma() {
        return this.device.vma();
    }

    /** What every scratch address of an acceleration structure build must be a multiple of. */
    public int scratchAlignment() {
        return this.scratchAlignment;
    }

    /** Rounds up to a power of two. Masks instead of dividing: device addresses may have their top bit set. */
    public static long alignUp(long value, long alignment) {
        return value + alignment - 1 & -alignment;
    }

    /** An unsigned 64-bit address; it may read as negative. */
    public long bufferAddress(long vkBuffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return VK12.vkGetBufferDeviceAddress(this.vkDevice(),
                    VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(vkBuffer));
        }
    }

    /** Records commands into the current frame, ordered after everything vanilla recorded so far. */
    public void runTransient(Consumer<VkCommandBuffer> commands) {
        VulkanCommandEncoder encoder = this.device.createCommandEncoder();
        VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();
        commands.accept(cb);
        memoryBarrier(cb);
        this.check(VK12.vkEndCommandBuffer(cb), "Failed to end command buffer");
        encoder.execute(cb);
    }

    /** Everything before is finished and visible to everything after, as between vanilla's own passes. */
    public static void memoryBarrier(VkCommandBuffer cb) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanCommandEncoder.memoryBarrier(cb, stack);
        }
    }

    /** Destroys something once no submitted frame can still be using it. */
    public void queueForDestroy(Destroyable destroyable) {
        this.device.createCommandEncoder().queueForDestroy(destroyable);
    }

    public void check(int result, String message) {
        VulkanUtils.crashIfFailure(this.device, result, message);
    }

    /** Names a Vulkan object for validation messages and captures. */
    public void label(int objectType, long handle, String label) {
        this.device.instance().debug().setObjectName(this.vkDevice(), objectType, handle, label);
    }
}
