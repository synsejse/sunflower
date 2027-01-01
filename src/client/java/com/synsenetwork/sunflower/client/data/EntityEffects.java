package com.synsenetwork.sunflower.client.data;

/**
 * What vanilla draws over the texture of an entity or item, in {@link LightWord#EFFECTS_MASK}. Mirrored in
 * {@code entity_effects.slang}.
 */
public final class EntityEffects {
    /** The lowest bits are how white a lit creeper or TNT is, up to this. */
    public static final int MAX_WHITE = 15;
    public static final int HURT = 1 << 4;
    /** A {@link Glint}. */
    public static final int GLINT_SHIFT = 5;
    public static final int GLINT_MASK = 3 << GLINT_SHIFT;

    /** The enchantment glint, which vanilla scales in three ways. The ordinals are {@code GLINT_*}. */
    public enum Glint {
        NONE, ITEM, ENTITY, ARMOR
    }

    private EntityEffects() {
    }
}
