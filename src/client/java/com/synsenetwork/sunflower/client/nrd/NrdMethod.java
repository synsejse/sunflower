package com.synsenetwork.sunflower.client.nrd;

/**
 * The denoisers in use, of {@code nrd::Denoiser}. RELAX was made for light from ReSTIR. REBLUR takes light in another
 * form, see {@code denoised_light.slang}. {@code NRDDescs.h} lists what each of them reads and writes.
 */
public enum NrdMethod {
    REBLUR_DIFFUSE(0, "REBLUR diffuse"),
    REBLUR_SPECULAR(3, "REBLUR reflections"),
    /** Both at once, for less than the two others take together. */
    REBLUR_DIFFUSE_SPECULAR(6, "REBLUR"),
    RELAX_DIFFUSE(10, "RELAX diffuse"),
    RELAX_SPECULAR(12, "RELAX reflections"),
    /** Both at once, for less than the two others take together. */
    RELAX_DIFFUSE_SPECULAR(14, "RELAX"),
    /** For shadows of a single light, which glass and water may tint. */
    SIGMA_SHADOW_TRANSLUCENCY(17, "SIGMA");

    final int value;
    /** For the device report. A signal is named only when it runs alone. */
    public final String label;

    NrdMethod(int value, String label) {
        this.value = value;
        this.label = label;
    }
}
