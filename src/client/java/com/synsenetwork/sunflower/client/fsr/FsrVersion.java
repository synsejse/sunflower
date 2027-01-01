package com.synsenetwork.sunflower.client.fsr;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.EXTShaderFloat8;
import org.lwjgl.vulkan.KHRCooperativeMatrix;
import org.lwjgl.vulkan.VKCapabilitiesDevice;
import org.lwjgl.vulkan.VkCooperativeMatrixPropertiesKHR;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.IntBuffer;

/**
 * The generations of FSR that a context can be made as. AMD's libraries for Windows hold both, and list the ones that
 * the device can run ({@code ffxQueryDescGetVersions}); each of the libraries for Linux holds one.
 */
public enum FsrVersion {
    /** A network, which AMD's library only offers to the GPUs it was made for. */
    FSR_4,
    /** Runs on any GPU. */
    FSR_3;

    /** Rows and columns of the matrices that FSR 4's network multiplies by. */
    private static final int MATRIX_SIZE = 16;

    /** @throws IllegalStateException if the device lacks what the upscaler's shaders declare */
    public void checkDevice(VkDevice device) {
        if (this != FSR_4) {
            return;
        }

        VKCapabilitiesDevice capabilities = device.getCapabilities();
        if (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8
                || !capabilities.VK_KHR_compute_shader_derivatives) {
            throw new IllegalStateException("device lacks VK_KHR_cooperative_matrix, VK_EXT_shader_float8 or "
                    + "VK_KHR_compute_shader_derivatives");
        }
        // See RayTracingFeatures.FSR_4_ON_LINUX.
        if (Platform.get() == Platform.LINUX && !capabilities.VK_EXT_cooperative_matrix_maintenance1) {
            throw new IllegalStateException("device lacks VK_EXT_cooperative_matrix_maintenance1");
        }
        if (!hasMatrices(device.getPhysicalDevice())) {
            throw new IllegalStateException("GPU doesn't multiply matrices of " + MATRIX_SIZE + "x" + MATRIX_SIZE
                    + " 8-bit floats");
        }
    }

    /** Vulkan leaves the sizes to the driver. NVIDIA's has matrices of 8-bit floats too, but with 32 rows. */
    private static boolean hasMatrices(VkPhysicalDevice physicalDevice) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            KHRCooperativeMatrix.vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR(physicalDevice, count, null);
            try (VkCooperativeMatrixPropertiesKHR.Buffer matrices =
                         VkCooperativeMatrixPropertiesKHR.calloc(count.get(0))) {
                matrices.forEach(VkCooperativeMatrixPropertiesKHR::sType$Default);
                KHRCooperativeMatrix.vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR(physicalDevice, count,
                        matrices);
                return matrices.stream().anyMatch(matrix -> matrix.KSize() == MATRIX_SIZE
                        && matrix.NSize() == MATRIX_SIZE
                        && matrix.BType() == EXTShaderFloat8.VK_COMPONENT_TYPE_FLOAT8_E4M3_EXT
                        && matrix.scope() == KHRCooperativeMatrix.VK_SCOPE_SUBGROUP_KHR);
            }
        }
    }

    /** AMD's Windows library can also list FSR 2. Only accept the requested upscaler. */
    boolean holds(String versionName) {
        return versionName.startsWith(this == FSR_4 ? "4." : "3.");
    }
}
