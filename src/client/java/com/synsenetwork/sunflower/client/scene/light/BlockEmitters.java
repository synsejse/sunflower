package com.synsenetwork.sunflower.client.scene.light;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

/** Knows what light each block state gives off and where in the block it comes from. Render thread only. */
public final class BlockEmitters {
    /**
     * A light in the shape of a cube, which has to enclose the glowing part of the block: shadow rays end at its
     * surface so that a lamp doesn't stand in its own light.
     *
     * @param radiance linear RGB that a surface facing the light receives at a distance of one block, over pi
     * @param haze     linear RGB of the glow in the air right at the block
     * @param range    where the light has faded out completely, in blocks
     * @param offset   the cube's center from the corner of the block
     * @param radius   half the cube's side, at most half a block
     * @param buriable whether the block fills its whole cube, so that it only gives light if a neighbour lets it out
     */
    record Emitter(Vector3fc radiance, Vector3fc haze, float range, Vec3 offset, float radius, boolean buriable) {
    }

    /** {@code EMITTER_MAX_RANGE} in {@code light_grid.slang}. */
    private static final float RANGE_PER_LEVEL = 1.25f;
    private static final float LEVEL_OF_A_TORCH = 14;
    static final float RADIANCE_OF_A_TORCH = 7;
    static final float RANGE_OF_A_TORCH = RANGE_PER_LEVEL * LEVEL_OF_A_TORCH;
    /** Lava covers whole lakes, which would outshine everything if each block counted as much as a glowstone. */
    private static final float LAVA_SCALE = 0.35f;
    /** The most haze that a block at a torch's light level may have, linear: that of a lantern's red. */
    private static final float MAX_HAZE_OF_A_TORCH = 70;

    private static final Vector3fc FLAME = new Vector3f(1.00f, 0.55f, 0.24f);
    private static final Vector3fc SOUL_FLAME = new Vector3f(0.16f, 0.72f, 0.85f);
    private static final Vector3fc COPPER_FLAME = new Vector3f(0.38f, 1.00f, 0.50f);
    private static final Vector3fc MOLTEN = new Vector3f(1.00f, 0.36f, 0.09f);
    private static final Vector3fc WARM_LAMP = new Vector3f(1.00f, 0.66f, 0.34f);
    private static final Vector3fc VERDANT = new Vector3f(0.62f, 1.00f, 0.55f);
    private static final Vector3fc PEARLESCENT = new Vector3f(1.00f, 0.66f, 0.90f);
    private static final Vector3fc REDSTONE = new Vector3f(1.00f, 0.13f, 0.06f);
    private static final Vector3fc SEA = new Vector3f(0.62f, 0.90f, 1.00f);
    private static final Vector3fc WHITE = new Vector3f(1.00f, 0.94f, 0.88f);
    private static final Vector3fc VIOLET = new Vector3f(0.58f, 0.26f, 1.00f);
    private static final Vector3fc SCULK = new Vector3f(0.10f, 0.65f, 0.75f);
    /** Dim, because it grows flat on the stone that it lights and would vanish in a bright spot. */
    private static final Vector3fc LICHEN = new Vector3f(0.09f, 0.25f, 0.23f);
    /** The hue of {@link #PORTAL_HAZE}, brighter than the light level alone would make it. */
    private static final Vector3fc PORTAL = new Vector3f(1.00f, 0.05f, 1.50f);

    // What Complementary's blocklightColors.glsl gives each of them, gamma-encoded.
    private static final Vector3fc FIRE_HAZE = new Vector3f(8.325f, 3.071f, 0.999f);
    private static final Vector3fc SOUL_HAZE = new Vector3f(0.3f, 2.0f, 2.2f);
    private static final Vector3fc COPPER_HAZE = new Vector3f(2.73f, 5.265f, 3.12f);
    private static final Vector3fc LAVA_HAZE = new Vector3f(12.675f, 3.51f, 0.78f);
    private static final Vector3fc LAMP_HAZE = new Vector3f(6.8f, 3.6f, 1.6f);
    private static final Vector3fc REDSTONE_HAZE = new Vector3f(4.0f, 0.1f, 0.1f);
    private static final Vector3fc PORTAL_HAZE = new Vector3f(1.44f, 0.32f, 1.76f);
    private static final Vector3fc AMETHYST_HAZE = new Vector3f(0.65f, 0.3f, 0.85f);
    private static final Vector3fc SCULK_HAZE = new Vector3f(0.05f, 0.15f, 0.2f);
    private static final Vector3fc USUAL_HAZE = new Vector3f(3.55f, 2.08f, 1.54f);
    /** The luminance and the brightest channel of {@link #USUAL_HAZE}, linear. */
    private static final float USUAL_HAZE_LUMA = 5.9f;
    private static final float USUAL_HAZE_BRIGHTEST = 12.6f;

    private static final Vec3 BLOCK_CENTER = new Vec3(0.5, 0.5, 0.5);

    /** @param haze gamma-encoded, unlike {@code color} */
    private record Glow(Vector3fc color, Vector3fc haze) {
    }

    private final Map<Block, Glow> glows = new IdentityHashMap<>();
    private final Map<BlockState, Emitter> emitters = new IdentityHashMap<>();
    /** For blocks that aren't in {@link #glows}, like those of other mods. The first lights come before any models. */
    private @Nullable TextureGlow textureGlow;

    public BlockEmitters() {
        this.glow(FLAME, FIRE_HAZE, 0.9f, Blocks.TORCH, Blocks.WALL_TORCH);
        this.glow(FLAME, FIRE_HAZE, 1, Blocks.LANTERN, Blocks.CAMPFIRE, Blocks.FIRE, Blocks.JACK_O_LANTERN);
        this.glow(FLAME, FIRE_HAZE, 0.7f, Blocks.FURNACE, Blocks.SMOKER, Blocks.BLAST_FURNACE);
        this.glow(FLAME, new Vector3f(7.82f, 3.06f, 0.68f), 1, Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT);
        this.glow(FLAME, FIRE_HAZE, 0.5f, Blocks.CANDLE, Blocks.CANDLE_CAKE);
        Blocks.DYED_CANDLE.forEach(candle -> this.glow(FLAME, FIRE_HAZE, 0.5f, candle));
        Blocks.DYED_CANDLE_CAKE.forEach(cake -> this.glow(FLAME, FIRE_HAZE, 0.5f, cake));
        this.glow(SOUL_FLAME, SOUL_HAZE, 1, Blocks.SOUL_TORCH, Blocks.SOUL_WALL_TORCH, Blocks.SOUL_LANTERN,
                Blocks.SOUL_CAMPFIRE, Blocks.SOUL_FIRE);
        this.glow(COPPER_FLAME, COPPER_HAZE, 1, Blocks.COPPER_TORCH, Blocks.COPPER_WALL_TORCH);
        Blocks.COPPER_LANTERN.forEach(lantern -> this.glow(COPPER_FLAME, COPPER_HAZE, 1, lantern));
        this.glow(MOLTEN, LAVA_HAZE, 1, Blocks.LAVA, Blocks.LAVA_CAULDRON);
        this.glow(MOLTEN, LAVA_HAZE, 0.1f, Blocks.MAGMA_BLOCK);

        this.glow(WARM_LAMP, LAMP_HAZE, 1, Blocks.GLOWSTONE, Blocks.REDSTONE_LAMP);
        this.glow(WARM_LAMP, new Vector3f(9.0f, 2.7f, 0.6f), 1, Blocks.SHROOMLIGHT);
        this.glow(WARM_LAMP, new Vector3f(5.5f, 4.25f, 1.75f), 1, Blocks.OCHRE_FROGLIGHT);
        this.glow(VERDANT, new Vector3f(3.2f, 4.75f, 2.8f), 1, Blocks.VERDANT_FROGLIGHT);
        this.glow(PEARLESCENT, new Vector3f(4.75f, 3.6f, 4.4f), 1, Blocks.PEARLESCENT_FROGLIGHT);
        this.glow(WARM_LAMP, new Vector3f(3.1f, 1.1f, 0.3f), 1, Blocks.TRIAL_SPAWNER, Blocks.VAULT);
        Blocks.COPPER_BULB.forEach(bulb -> this.glow(WARM_LAMP, LAMP_HAZE, 1, bulb));
        this.glow(REDSTONE, REDSTONE_HAZE, 0.4f, Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH);
        this.glow(REDSTONE, REDSTONE_HAZE, 0.5f, Blocks.REDSTONE_ORE, Blocks.DEEPSLATE_REDSTONE_ORE);
        this.glow(SEA, new Vector3f(3.4f, 4.25f, 5.1f), 1, Blocks.SEA_LANTERN, Blocks.CONDUIT);
        this.glow(SEA, new Vector3f(2.1f, 4.5f, 6.0f), 1, Blocks.BEACON);
        this.glow(WHITE, new Vector3f(4), 1, Blocks.END_ROD);
        this.glow(WHITE, USUAL_HAZE, 1, Blocks.LIGHT);

        this.glow(VIOLET, PORTAL_HAZE, 1, Blocks.CRYING_OBSIDIAN);
        this.glow(PORTAL, PORTAL_HAZE, 2, Blocks.NETHER_PORTAL);
        this.glow(VIOLET, LAMP_HAZE, 0.5f, Blocks.RESPAWN_ANCHOR);
        this.glow(VIOLET, AMETHYST_HAZE, 1, Blocks.AMETHYST_CLUSTER, Blocks.LARGE_AMETHYST_BUD,
                Blocks.MEDIUM_AMETHYST_BUD, Blocks.SMALL_AMETHYST_BUD);
        this.glow(VIOLET, new Vector3f(1.4f, 1.1f, 0.5f), 1, Blocks.ENCHANTING_TABLE);
        this.glow(SCULK, AMETHYST_HAZE, 1, Blocks.CALIBRATED_SCULK_SENSOR);
        this.glow(SCULK, SCULK_HAZE, 1, Blocks.SCULK_SENSOR, Blocks.SCULK_CATALYST);
        this.glow(LICHEN, new Vector3f(0.8f, 1.1f, 1.1f), 1, Blocks.GLOW_LICHEN);
        this.glow(SCULK, USUAL_HAZE, 1, Blocks.ENDER_CHEST, Blocks.END_PORTAL);
        this.glow(SCULK, USUAL_HAZE, 1, Blocks.END_GATEWAY);
    }

    /** Only for states whose light emission isn't 0. */
    Emitter of(BlockState state) {
        if (this.textureGlow != null && !this.textureGlow.isCurrent()) {
            this.textureGlow = null;
            this.emitters.clear();
        }
        return this.emitters.computeIfAbsent(state, this::describe);
    }

    private void glow(Vector3fc color, Vector3fc haze, float hazeScale, Block... blocks) {
        Glow glow = new Glow(color, haze.mul(hazeScale, new Vector3f()));
        for (Block block : blocks) {
            this.glows.put(block, glow);
        }
    }

    private Emitter describe(BlockState state) {
        Glow glow = this.glows.get(state.getBlock());
        if (glow == null) {
            glow = this.glowOfTextures(state);
        }

        int level = state.getLightEmission();
        boolean lava = state.is(Blocks.LAVA);
        float brightness = (level * level) / (LEVEL_OF_A_TORCH * LEVEL_OF_A_TORCH);
        Vector3fc radiance = glow.color.mul(RADIANCE_OF_A_TORCH * brightness * (lava ? LAVA_SCALE : 1), new Vector3f());

        // Lights are drawn by their radiance, so a mushroom with the haze of a lamp would be found rarely and then
        // count for hundreds, which shows as bright specks.
        Vector3f haze = glow.haze.mul(glow.haze, new Vector3f());
        float maxHaze = MAX_HAZE_OF_A_TORCH * brightness;
        float brightest = haze.get(haze.maxComponent());
        if (!lava && brightest > maxHaze) {
            haze.mul(maxHaze / brightest);
        }
        float range = level * RANGE_PER_LEVEL;

        return switch (state.getBlock()) {
            case BaseTorchBlock ignored when state.hasProperty(BlockStateProperties.HORIZONTAL_FACING) -> {
                Direction awayFromWall = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
                yield new Emitter(radiance, haze, range, new Vec3(0.5 - awayFromWall.getStepX() * 0.26, 0.83,
                        0.5 - awayFromWall.getStepZ() * 0.26), 0.12f, false);
            }
            case BaseTorchBlock ignored -> new Emitter(radiance, haze, range, new Vec3(0.5, 0.68, 0.5), 0.12f, false);
            case LanternBlock ignored -> new Emitter(radiance, haze, range,
                    new Vec3(0.5, state.getValue(LanternBlock.HANGING) ? 0.35 : 0.28, 0.5), 0.28f, false);
            case CandleBlock ignored -> new Emitter(radiance, haze, range, new Vec3(0.5, 0.45, 0.5), 0.2f, false);
            case CandleCakeBlock ignored -> new Emitter(radiance, haze, range, new Vec3(0.5, 0.85, 0.5), 0.14f, false);
            default -> this.fromShape(state, radiance, haze, range, lava || state.isSolidRender());
        };
    }

    /** Small blocks glow where they are, all others from the whole cube. */
    private Emitter fromShape(BlockState state, Vector3fc radiance, Vector3fc haze, float range,
                              boolean buriable) {
        VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (!buriable && !shape.isEmpty()) {
            AABB bounds = shape.bounds();
            double radius = Math.max(bounds.getXsize(), Math.max(bounds.getYsize(), bounds.getZsize())) * 0.5;
            if (radius < 0.3) {
                return new Emitter(radiance, haze, range, bounds.getCenter(), (float) radius, false);
            }
        }
        return new Emitter(radiance, haze, range, BLOCK_CENTER, 0.5f, buriable);
    }

    /** With haze in the color of the light, about as much as other blocks have. */
    private Glow glowOfTextures(BlockState state) {
        if (this.textureGlow == null) {
            this.textureGlow = new TextureGlow();
        }

        Vector3f color = this.textureGlow.of(state);
        float luma = color.dot(0.2126f, 0.7152f, 0.0722f);
        if (luma == 0) {
            return new Glow(WARM_LAMP, USUAL_HAZE);
        }

        Vector3f haze = color.mul(Math.min(USUAL_HAZE_LUMA / luma, USUAL_HAZE_BRIGHTEST), new Vector3f());
        haze.set((float) Math.sqrt(haze.x), (float) Math.sqrt(haze.y), (float) Math.sqrt(haze.z));
        return new Glow(color, haze);
    }
}
