package com.synsenetwork.sunflower.client.render.environment;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.Map;

/**
 * The mood that a biome sets with the color of its fog and how near that is. Mods go by it more than vanilla does. All
 * colors are gamma-encoded.
 */
final class BiomeAir {
    private static final Map<ResourceKey<Biome>, Vector3fc> NETHER_COLORS = Map.of(
            Biomes.NETHER_WASTES, new Vector3f(0.4F, 0.14F, 0.06F),
            Biomes.CRIMSON_FOREST, new Vector3f(0.36F, 0.07F, 0.05F),
            Biomes.WARPED_FOREST, new Vector3f(0.18F, 0.1F, 0.25F),
            Biomes.BASALT_DELTAS, new Vector3f(0.25F, 0.235F, 0.23F),
            Biomes.SOUL_SAND_VALLEY, new Vector3f(0.1F, 0.24F, 0.24F));
    private static final Vector3fc NO_COLOR = new Vector3f();
    /**
     * How far the fog of a biome that isn't in the list is washed out to grey. Mods have fogs without any green, which
     * would leave the whole picture in one glaring color, while none of the colors above goes without a channel.
     */
    private static final float NETHER_COLOR_GREY = 0.15F;
    /** The brightest channel of the darkest fog that isn't meant to be black. */
    private static final float DARKEST_FOG = 0.05F;
    /** Of the End's light. {@code END_LUMINANCE} in {@code sky/atmosphere.slang} is its luminance. */
    private static final Vector3fc END_COLOR = new Vector3f(0.68F, 0.51F, 1.07F);
    /** How far the fog of a biome with its own is washed out to grey, as nothing but that light falls on the ground. */
    private static final float END_COLOR_GREY = 0.35F;
    /** The brightest channel of the fog in vanilla's End. Biomes with a darker one are darker, down to this share. */
    private static final float END_FOG = 0x18 / 255F;
    private static final float DARKEST_END = 0.45F;
    private static final Vector3fc LUMINANCE = new Vector3f(0.2126F, 0.7152F, 0.0722F);
    /** Of the fog in most of the Overworld, and after how many blocks it hides everything. */
    private static final Vector3fc OVERWORLD_FOG = new Vector3f(0xC0, 0xD8, 0xFF).div(255);
    private static final float OVERWORLD_FOG_BLOCKS = 1024;

    private final SmoothedValue[] color = {
            new SmoothedValue(1.5F, 1.5F), new SmoothedValue(1.5F, 1.5F), new SmoothedValue(1.5F, 1.5F)};
    /** How much of the Nether's color is that of a biome with its own. */
    private final SmoothedValue netherColorShare = new SmoothedValue(1.5F, 1.5F);
    /** The same for the End's color. */
    private final SmoothedValue endColorShare = new SmoothedValue(1.5F, 1.5F);
    private final SmoothedValue density = new SmoothedValue(1.5F, 1.5F);

    /** What the biome makes of the color of the Overworld's haze, as a factor. */
    Vector3f followOverworld(ClientLevel level, Holder<Biome> biome, float seconds) {
        Vector3fc usual = level.dimensionType().attributes()
                .applyModifier(EnvironmentAttributes.FOG_COLOR, OVERWORLD_FOG);
        Vector3fc own = biome.value().getAttributes().applyModifier(EnvironmentAttributes.FOG_COLOR, usual);
        return this.followColor(own.div(OVERWORLD_FOG, new Vector3f()), seconds);
    }

    Vector3f followNether(Holder<Biome> biome, LevelRenderState state, float seconds) {
        Vector3fc known = biome.unwrapKey().map(NETHER_COLORS::get)
                .orElse(null);
        Vector3f color = this.followColor(known != null ? known : NO_COLOR, seconds);

        Vector4f fog = state.cameraRenderState.fogData.color;
        Vector3f usual = new Vector3f(fog.x, fog.y, fog.z);
        float brightest = usual.get(usual.maxComponent());
        if (brightest > 0) {
            // Vanilla's fogs are too dark to light the Nether, but a black one is meant to be dark.
            usual.mul(0.6F + 0.2F * Math.min(brightest / DARKEST_FOG, 1) / usual.length());
            usual.lerp(new Vector3f(usual.get(usual.maxComponent())), NETHER_COLOR_GREY);
        }
        return usual.lerp(color, this.netherColorShare.follow(known != null ? 1 : 0, seconds));
    }

    /** Vanilla's biomes have no fog of their own there. */
    Vector3f followEnd(Holder<Biome> biome, LevelRenderState state, float seconds) {
        boolean hasOwn = biome.value().getAttributes().contains(EnvironmentAttributes.FOG_COLOR);
        float share = this.endColorShare.follow(hasOwn ? 1 : 0, seconds);
        Vector4f fog = state.cameraRenderState.fogData.color;
        Vector3f hue = new Vector3f(fog.x, fog.y, fog.z);
        float brightest = hue.get(hue.maxComponent());

        Vector3f own = new Vector3f(END_COLOR);
        if (brightest > 0) {
            hue.div(brightest).lerp(new Vector3f(1), END_COLOR_GREY);
            // As bright as in other biomes, with a square to decode the colors.
            hue.mul((float) Math.sqrt(END_COLOR.mul(END_COLOR, new Vector3f()).dot(LUMINANCE)
                    / hue.mul(hue, new Vector3f()).dot(LUMINANCE)));
            own.lerp(hue, Math.min(brightest / DARKEST_FOG, 1));
        }
        own.mul(Math.clamp(brightest / END_FOG, DARKEST_END, 1));
        return own.lerp(END_COLOR, 1 - share);
    }

    /** How much thicker than usual the Overworld's fog is, as the inverse of the blocks after which it hides all. */
    float followDensity(ClientLevel level, Holder<Biome> biome, float seconds) {
        float usual = level.dimensionType().attributes()
                .applyModifier(EnvironmentAttributes.FOG_END_DISTANCE, OVERWORLD_FOG_BLOCKS);
        float own = biome.value().getAttributes().applyModifier(EnvironmentAttributes.FOG_END_DISTANCE, usual);
        return this.density.follow(Math.max(1 / Math.max(own, 1) - 1 / OVERWORLD_FOG_BLOCKS, 0), seconds);
    }

    private Vector3f followColor(Vector3fc target, float seconds) {
        return new Vector3f(this.color[0].follow(target.x(), seconds), this.color[1].follow(target.y(), seconds),
                this.color[2].follow(target.z(), seconds));
    }
}
