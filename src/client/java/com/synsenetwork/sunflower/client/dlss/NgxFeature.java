package com.synsenetwork.sunflower.client.dlss;

/**
 * The features of NGX that the game uses.
 *
 * @param id     {@code NVSDK_NGX_Feature}
 * @param prefix what the names of its capability parameters start with ({@code nvsdk_ngx_defs.h},
 *               {@code nvsdk_ngx_defs_dlssd.h})
 * @param title  for messages
 */
public enum NgxFeature {
    SUPER_RESOLUTION(1, "SuperSampling", "DLSS"),
    RAY_RECONSTRUCTION(13, "SuperSamplingDenoising", "DLSS Ray Reconstruction");

    final int id;
    final String prefix;
    final String title;

    NgxFeature(int id, String prefix, String title) {
        this.id = id;
        this.prefix = prefix;
        this.title = title;
    }
}
