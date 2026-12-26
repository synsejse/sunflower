package com.synsenetwork.sunflower.client.scene.section;

/**
 * What lies where in the last word of a vertex in {@code DefaultVertexFormat.BLOCK}. Vanilla keeps the light of the
 * block and the sky in two of its bytes and leaves the others at 0, where the mod puts what it knows of the quad, for
 * each kind of geometry something else. Mirrored in {@code LightWord} of {@code vertex_light_word.slang}.
 */
public final class LightWord {
    /** Where the word begins in a vertex, in bytes. */
    public static final int OFFSET = 24;
    /** Vanilla's own bytes. */
    public static final int VANILLA_MASK = 0x00FF00FF;

    // Of solid and cutout terrain.
    /** How far wind moves the vertex, up to {@link #MAX_WAVE_STRENGTH}. */
    public static final int WAVE_STRENGTH_SHIFT = 8;
    public static final int MAX_WAVE_STRENGTH = 63;
    /** A {@code FoliageType.Wave}. */
    public static final int WAVE_SHIFT = 14;
    /** A {@code FoliageType.Shading}. */
    public static final int SHADING_SHIFT = 24;
    /** The upper edge of a distant block's side looks like its top, as with grass. See {@code DistantMaterials}. */
    public static final int FRINGE_BIT = 1 << 26;
    /** Whether the plant gives way to whoever walks through it. */
    public static final int BENDS_SHIFT = 27;
    /** The light level that the model gives the quad by itself. */
    public static final int MODEL_LIGHT_SHIFT = 28;

    // Of translucent terrain.
    /** A {@code TranslucentBlock}. */
    public static final int TRANSLUCENT_BLOCK_SHIFT = 8;
    /** The end of a pane that the next one covers, or the surface of water where more falls in. */
    public static final int COVERED_BIT = 1 << 12;
    /** Which blocks around glass are the same glass, one bit each. */
    public static final int CONNECTIONS_SHIFT = 24;
    /** How much air there is in water, see {@code FallingWater}. */
    public static final int AIR_SHIFT = 24;

    // Of what moves.
    /** What vanilla draws over the texture. */
    public static final int EFFECTS_SHIFT = 8;
    public static final int EFFECTS_MASK = 0xFF << EFFECTS_SHIFT;
    /** How much of vanilla's block light a particle gives off itself. */
    public static final int OWN_LIGHT_SHIFT = 24;

    private LightWord() {
    }
}
