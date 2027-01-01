package com.synsenetwork.sunflower.client.data;

/** The bits of {@link GeometryRecord#flags}, mirrored by {@code FLAG_*} in {@code terrain.slang}. */
public final class GeometryFlags {
    public static final int DYNAMIC = 1;
    public static final int TWO_SIDED = 2;
    public static final int UNLIT = 4;
    public static final int ADDITIVE = 8;
    /** Foliage that moves in the wind, see {@code waving_update_pass.slang}. */
    public static final int WAVING = 16;
    /** The player's own hands and what they hold, see {@code CameraView.fromOverlay}. */
    public static final int HAND = 32;
    public static final int END_PORTAL = 1 << 16;
    public static final int WATER_MASK = 1 << 17;
    /** Drops of water, which look like our rain whatever color their texture has. */
    public static final int WATER_DROP = 1 << 18;
    /** Bolts of lightning, which are far brighter than vanilla's colors can be. */
    public static final int LIGHTNING = 1 << 19;
    /** Flames, beams, particles and see-through parts of entities, which don't block any light. */
    public static final int SHADOWLESS = 1 << 20;

    private GeometryFlags() {
    }
}
