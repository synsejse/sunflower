package com.synsenetwork.sunflower.client.data;

/** Which rays see an instance of the TLAS, mirrored by {@code MASK_*} in {@code terrain.slang}. */
public final class InstanceMask {
    /** No ray does. */
    public static final int NONE = 0;
    public static final int OPAQUE = 1;
    public static final int TRANSLUCENT = 2;
    /** Entities and block entities outside the camera's view. */
    public static final int OUT_OF_VIEW = 4;
    /** The player's own hands, which only the rays of their pass see: they are smaller and closer than they look. */
    public static final int HAND = 8;
    public static final int HAND_TRANSLUCENT = 16;
    /** The body hidden in first person. It casts direct shadows and appears in reflections. */
    public static final int FIRST_PERSON = 32;

    private InstanceMask() {
    }
}
