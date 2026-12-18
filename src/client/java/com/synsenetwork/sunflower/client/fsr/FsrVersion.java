package com.synsenetwork.sunflower.client.fsr;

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
     * Whether a version that a library lists is of this generation. The older ones go by several numbers: the
     * upscaler is {@code 3.1.6} where its frame generation is {@code 1.1.3}, and AMD's libraries still hold FSR 2.
     */
    boolean holds(String versionName) {
        return versionName.startsWith(FSR_4_PREFIX) == (this == FSR_4);
    }
}
