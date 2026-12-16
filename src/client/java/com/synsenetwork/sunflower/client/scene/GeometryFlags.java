package com.synsenetwork.sunflower.client.scene;

/** The bits of {@code GeometryRecord.flags}, mirrored by {@code FLAG_*} in {@code terrain.slang}. */
final class GeometryFlags {
    static final int DYNAMIC = 1;
    static final int TWO_SIDED = 2;
    static final int UNLIT = 4;
    static final int ADDITIVE = 8;
    static final int WAVING = 16;
    static final int END_PORTAL = 1 << 16;
    static final int WATER_MASK = 1 << 17;

    private GeometryFlags() {
    }
}
