package com.synsenetwork.sunflower.client.render.photo;

import com.synsenetwork.sunflower.client.config.SunflowerConfig;
import com.synsenetwork.sunflower.client.render.post.PictureLook;

/** What the player sets in the photo mode. The look starts as in the game, and nothing of it is saved. */
public final class PhotoSettings {
    private static final float DEFAULT_FOCUS_DISTANCE = 8;

    /** In degrees, from the top of the picture to its bottom. */
    public float fieldOfView;
    /** In degrees, clockwise. */
    public float roll;
    /** How many pixels the photo has for one of the window, each way. */
    public int photoScale;

    /** See {@link PhotoLens}. */
    public float apertureCm;
    public float focusDistance;

    public PhotoPlayer player;
    public PhotoSky sky;

    /** Each stop doubles the light. */
    public float exposureStops;
    public float contrast;
    public float saturation;
    public float warmth;
    public float vignette;

    private float gameExposure;

    PhotoSettings(SunflowerConfig config, float fieldOfView, PhotoSky sky) {
        this.reset(config, fieldOfView, sky);
    }

    /** @param sky the world's own */
    void reset(SunflowerConfig config, float fieldOfView, PhotoSky sky) {
        this.fieldOfView = fieldOfView;
        this.roll = 0;
        this.photoScale = 1;
        this.apertureCm = 0;
        this.focusDistance = DEFAULT_FOCUS_DISTANCE;
        this.player = PhotoPlayer.IN_GAME;
        this.sky = sky;

        PictureLook look = PictureLook.of(config);
        this.gameExposure = look.exposure();
        this.exposureStops = 0;
        this.contrast = look.contrast();
        this.saturation = look.saturation();
        this.warmth = look.warmth();
        this.vignette = look.vignette();
    }

    PhotoLens lens() {
        return new PhotoLens(this.apertureCm, this.focusDistance);
    }

    PictureLook look() {
        float exposure = this.gameExposure * (float) Math.pow(2, this.exposureStops);
        return new PictureLook(exposure, this.contrast, this.saturation, this.warmth, this.vignette);
    }
}
