package com.synsenetwork.sunflower.client.fsr;

/**
 * The generations of FSR that a context can be made as. AMD's libraries for Windows hold both, and list the ones that
 * the device can run ({@code ffxQueryDescGetVersions}); each of the libraries for Linux holds one.
 */
public enum FsrVersion {
    /** A network, which AMD's library only offers to the GPUs it was made for. */
    FSR_4("4."),
    /** Runs on any GPU. */
    FSR_3("3.1");

    /** What the names of its versions start with, as in {@code 3.1.6}. */
    final String family;

    FsrVersion(String family) {
        this.family = family;
    }
}
