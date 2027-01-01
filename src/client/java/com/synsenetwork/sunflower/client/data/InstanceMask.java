package com.synsenetwork.sunflower.client.data;

/** Which rays see an instance of the TLAS, mirrored by {@code MASK_*} in {@code terrain.slang}. */
public final class InstanceMask {
    /** No ray does. */
    public static final int NONE = 0;
    public static final int OPAQUE = 1;
    public static final int TRANSLUCENT = 2;
    /** What is there but not in view: the camera's own player and what is behind it. Its rays pass through these. */
    public static final int OUT_OF_VIEW = 4;
    /** The player's own hands, which only the rays of their pass see: they are smaller and closer than they look. */
    public static final int HAND = 8;
    public static final int HAND_TRANSLUCENT = 16;

    private InstanceMask() {
    }
}
