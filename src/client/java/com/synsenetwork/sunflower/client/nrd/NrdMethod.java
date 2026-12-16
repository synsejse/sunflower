package com.synsenetwork.sunflower.client.nrd;

/**
 * The denoisers in use, of {@code nrd::Denoiser}. RELAX was made for light from ReSTIR. {@code NRDDescs.h} lists what
 * each of them reads and writes.
 */
public enum NrdMethod {
    RELAX_DIFFUSE(10),
    RELAX_SPECULAR(12),
    /** Both at once, for less than the two others take together. */
    RELAX_DIFFUSE_SPECULAR(14),
    /** For shadows of a single light, which glass and water may tint. */
    SIGMA_SHADOW_TRANSLUCENCY(17);

    final int value;

    NrdMethod(int value) {
        this.value = value;
    }
}
