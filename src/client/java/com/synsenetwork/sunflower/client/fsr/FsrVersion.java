package com.synsenetwork.sunflower.client.fsr;

import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.VKCapabilitiesDevice;

/**
 * The generations of FSR that a context can be made as. AMD's libraries for Windows hold both, and list the ones that
 * the device can run ({@code ffxQueryDescGetVersions}); each of the libraries for Linux holds one.
 */
public enum FsrVersion {
    /** A network, which AMD's library only offers to the GPUs it was made for. */
    FSR_4,
    /** Runs on any GPU. */
    FSR_3;

    /** What the names of FSR 4's versions start with, as in {@code 4.1.2}. */
    private static final String FSR_4_PREFIX = "4.";

    /**
     * For the upscaler and the frame generation alike, whose networks are of one kind.
     *
     * @throws IllegalStateException if the device was created without what the shaders of this generation declare
     */
    public void checkDevice(VKCapabilitiesDevice capabilities) {
        if (this != FSR_4) {
            return;
        }

        if (!capabilities.VK_KHR_cooperative_matrix || !capabilities.VK_EXT_shader_float8
                || !capabilities.VK_KHR_compute_shader_derivatives) {
            throw new IllegalStateException("device lacks VK_KHR_cooperative_matrix, VK_EXT_shader_float8 or "
                    + "VK_KHR_compute_shader_derivatives");
        }
        // See RayTracingFeatures.FSR_4_ON_LINUX.
        if (Platform.get() == Platform.LINUX && !capabilities.VK_EXT_cooperative_matrix_maintenance1) {
            throw new IllegalStateException("device lacks VK_EXT_cooperative_matrix_maintenance1");
        }
    }

    /**
     * Whether a version that a library lists is of this generation. The older ones go by several numbers: the
     * upscaler is {@code 3.1.6} where its frame generation is {@code 1.1.3}, and AMD's libraries still hold FSR 2.
     */
    boolean holds(String versionName) {
        return versionName.startsWith(FSR_4_PREFIX) == (this == FSR_4);
    }
}
