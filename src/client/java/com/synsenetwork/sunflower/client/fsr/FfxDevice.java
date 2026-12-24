package com.synsenetwork.sunflower.client.fsr;

import com.synsenetwork.sunflower.client.vulkan.SunflowerVulkanContext;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The device as AMD's libraries see it, which ask it for every Vulkan function by name.
 *
 * <p>FSR 3.1 destroys the image views of what it was given once it has recorded four more times. Frame generation
 * records twice a frame, so the frame before may still be on the GPU ({@code VUID-vkDestroyImageView-imageView-01026}).
 * This gives the libraries a function of ours in place of Vulkan's, which waits until no submitted frame can use the
 * view.
 */
final class FfxDevice {
    /** {@code VkDeviceContext} of ffx_api_vk.h. */
    static final long CONTEXT_BYTES = 24;
    private static final long CONTEXT_DEVICE = 0;
    private static final long CONTEXT_PHYSICAL_DEVICE = 8;
    private static final long CONTEXT_GET_DEVICE_PROC_ADDR = 16;

    private final SunflowerVulkanContext ctx;
    private final MemorySegment functionAddress;
    private final MemorySegment destroyImageView;

    FfxDevice(SunflowerVulkanContext ctx) {
        this.ctx = ctx;
        this.functionAddress = this.upcall("functionAddress",
                MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class),
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
        this.destroyImageView = this.upcall("destroyImageView",
                MethodType.methodType(void.class, MemorySegment.class, long.class, MemorySegment.class),
                FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, ADDRESS));
    }

    /** Fills in a {@code VkDeviceContext}. */
    void describe(MemorySegment desc, long offset) {
        VkDevice device = this.ctx.vkDevice();
        desc.set(JAVA_LONG, offset + CONTEXT_DEVICE, device.address());
        desc.set(JAVA_LONG, offset + CONTEXT_PHYSICAL_DEVICE, device.getPhysicalDevice().address());
        desc.set(ADDRESS, offset + CONTEXT_GET_DEVICE_PROC_ADDR, this.functionAddress);
    }

    /** Lives as long as the game, like the library that calls it. */
    private MemorySegment upcall(String method, MethodType type, FunctionDescriptor function) {
        try {
            MethodHandle target = MethodHandles.lookup().findVirtual(FfxDevice.class, method, type).bindTo(this);
            return Linker.nativeLinker().upcallStub(target, function, Arena.global());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot create the callback " + method, e);
        }
    }

    /** {@code vkGetDeviceProcAddr} */
    private MemorySegment functionAddress(MemorySegment device, MemorySegment name) {
        if (name.reinterpret(Long.MAX_VALUE).getString(0).equals("vkDestroyImageView")) {
            return this.destroyImageView;
        }
        return MemorySegment.ofAddress(VK12.nvkGetDeviceProcAddr(this.ctx.vkDevice(), name.address()));
    }

    /** {@code vkDestroyImageView}. The libraries pass no allocator. */
    private void destroyImageView(MemorySegment device, long view, MemorySegment allocator) {
        this.ctx.queueForDestroy(() -> VK12.vkDestroyImageView(this.ctx.vkDevice(), view, null));
    }
}
