package com.synsenetwork.sunflower.client.scene;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.IdentityHashMap;
import java.util.Map;

/** Knows what light each block state gives off and where in the block it comes from. Render thread only. */
final class BlockEmitters {
    /**
     * A light in the shape of a cube, which has to enclose the glowing part of the block: shadow rays end at its surface
     * so that a lamp doesn't stand in its own light.
     *
     * @param radiance linear RGB that a surface facing the light receives at a distance of one block, over pi
     * @param range    where the light has faded out completely, in blocks
     * @param offset   the cube's center from the corner of the block
     * @param radius   half the cube's side, at most half a block
     * @param buriable whether the block fills its whole cube, so that it only gives light if a neighbour lets it out
     */
    record Emitter(Vector3fc radiance, float range, Vec3 offset, float radius, boolean buriable) {
    }

    /** {@code EMITTER_MAX_RANGE} in {@code lights.slang}. */
    private static final float RANGE_PER_LEVEL = 1.25f;
    private static final float RADIANCE_OF_A_TORCH = 7;
    private static final float LEVEL_OF_A_TORCH = 14;
    /** Lava covers whole lakes, which would outshine everything if each block counted as much as a glowstone. */
    private static final float LAVA_SCALE = 0.35f;

    private static final Vector3fc FLAME = new Vector3f(1.00f, 0.55f, 0.24f);
    private static final Vector3fc SOUL_FLAME = new Vector3f(0.16f, 0.72f, 0.85f);
    private static final Vector3fc COPPER_FLAME = new Vector3f(0.38f, 1.00f, 0.50f);
    private static final Vector3fc MOLTEN = new Vector3f(1.00f, 0.36f, 0.09f);
    private static final Vector3fc WARM_LAMP = new Vector3f(1.00f, 0.66f, 0.34f);
    private static final Vector3fc REDSTONE = new Vector3f(1.00f, 0.13f, 0.06f);
    private static final Vector3fc SEA = new Vector3f(0.62f, 0.90f, 1.00f);
    private static final Vector3fc WHITE = new Vector3f(1.00f, 0.94f, 0.88f);
    private static final Vector3fc VIOLET = new Vector3f(0.58f, 0.26f, 1.00f);
    private static final Vector3fc SCULK = new Vector3f(0.10f, 0.65f, 0.75f);

    private static final Vec3 BLOCK_CENTER = new Vec3(0.5, 0.5, 0.5);

    private final Map<Block, Vector3fc> colors = new IdentityHashMap<>();
    private final Map<BlockState, Emitter> emitters = new IdentityHashMap<>();

    BlockEmitters() {
        this.color(FLAME, Blocks.TORCH, Blocks.WALL_TORCH, Blocks.LANTERN, Blocks.CAMPFIRE, Blocks.FIRE,
                Blocks.JACK_O_LANTERN, Blocks.CANDLE, Blocks.CANDLE_CAKE, Blocks.FURNACE, Blocks.SMOKER,
                Blocks.BLAST_FURNACE, Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT);
        Blocks.DYED_CANDLE.forEach(candle -> this.color(FLAME, candle));
        Blocks.DYED_CANDLE_CAKE.forEach(cake -> this.color(FLAME, cake));
        this.color(SOUL_FLAME, Blocks.SOUL_TORCH, Blocks.SOUL_WALL_TORCH, Blocks.SOUL_LANTERN, Blocks.SOUL_CAMPFIRE,
                Blocks.SOUL_FIRE);
        this.color(COPPER_FLAME, Blocks.COPPER_TORCH, Blocks.COPPER_WALL_TORCH);
        Blocks.COPPER_LANTERN.forEach(lantern -> this.color(COPPER_FLAME, lantern));
        this.color(MOLTEN, Blocks.LAVA, Blocks.LAVA_CAULDRON, Blocks.MAGMA_BLOCK);
        this.color(WARM_LAMP, Blocks.GLOWSTONE, Blocks.SHROOMLIGHT, Blocks.REDSTONE_LAMP, Blocks.OCHRE_FROGLIGHT,
                Blocks.TRIAL_SPAWNER, Blocks.VAULT);
        Blocks.COPPER_BULB.forEach(bulb -> this.color(WARM_LAMP, bulb));
        this.color(REDSTONE, Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH, Blocks.REDSTONE_ORE,
                Blocks.DEEPSLATE_REDSTONE_ORE);
        this.color(SEA, Blocks.SEA_LANTERN, Blocks.CONDUIT, Blocks.BEACON);
        this.color(WHITE, Blocks.END_ROD, Blocks.LIGHT);
        this.color(VIOLET, Blocks.CRYING_OBSIDIAN, Blocks.NETHER_PORTAL, Blocks.RESPAWN_ANCHOR,
                Blocks.AMETHYST_CLUSTER, Blocks.LARGE_AMETHYST_BUD, Blocks.MEDIUM_AMETHYST_BUD,
                Blocks.SMALL_AMETHYST_BUD, Blocks.ENCHANTING_TABLE);
        this.color(SCULK, Blocks.SCULK_SENSOR, Blocks.CALIBRATED_SCULK_SENSOR, Blocks.SCULK_CATALYST,
                Blocks.GLOW_LICHEN, Blocks.ENDER_CHEST, Blocks.END_PORTAL);
    }

    /** Only for states whose light emission isn't 0. */
    Emitter of(BlockState state) {
        return this.emitters.computeIfAbsent(state, this::describe);
    }

    private void color(Vector3fc color, Block... blocks) {
        for (Block block : blocks) {
            this.colors.put(block, color);
        }
    }

    private Emitter describe(BlockState state) {
        Vector3fc color = this.colors.get(state.getBlock());
        if (color == null) {
            color = this.mapColor(state);
        }

        int level = state.getLightEmission();
        boolean lava = state.is(Blocks.LAVA);
        float strength = RADIANCE_OF_A_TORCH * (level * level) / (LEVEL_OF_A_TORCH * LEVEL_OF_A_TORCH)
                * (lava ? LAVA_SCALE : 1);
        Vector3fc radiance = color.mul(strength, new Vector3f());
        float range = level * RANGE_PER_LEVEL;

        return switch (state.getBlock()) {
            case BaseTorchBlock ignored when state.hasProperty(BlockStateProperties.HORIZONTAL_FACING) -> {
                Direction awayFromWall = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
                yield new Emitter(radiance, range, new Vec3(0.5 - awayFromWall.getStepX() * 0.26, 0.83,
                        0.5 - awayFromWall.getStepZ() * 0.26), 0.12f, false);
            }
            case BaseTorchBlock ignored -> new Emitter(radiance, range, new Vec3(0.5, 0.68, 0.5), 0.12f, false);
            case LanternBlock ignored -> new Emitter(radiance, range,
                    new Vec3(0.5, state.getValue(LanternBlock.HANGING) ? 0.35 : 0.28, 0.5), 0.28f, false);
            case CandleBlock ignored -> new Emitter(radiance, range, new Vec3(0.5, 0.45, 0.5), 0.2f, false);
            case CandleCakeBlock ignored -> new Emitter(radiance, range, new Vec3(0.5, 0.85, 0.5), 0.14f, false);
            default -> this.fromShape(state, radiance, range, lava || state.isSolidRender());
        };
    }

    /** Small blocks glow where they are, all others from the whole cube. */
    private Emitter fromShape(BlockState state, Vector3fc radiance, float range, boolean buriable) {
        var shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (!buriable && !shape.isEmpty()) {
            var bounds = shape.bounds();
            double radius = Math.max(bounds.getXsize(), Math.max(bounds.getYsize(), bounds.getZsize())) * 0.5;
            if (radius < 0.3) {
                return new Emitter(radiance, range, bounds.getCenter(), (float) radius, false);
            }
        }
        return new Emitter(radiance, range, BLOCK_CENTER, 0.5f, buriable);
    }

    /** The block's color on maps, as bright as it goes and half washed out to a warm white. */
    private Vector3fc mapColor(BlockState state) {
        int color = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        Vector3f linear = new Vector3f(ARGB.redFloat(color), ARGB.greenFloat(color), ARGB.blueFloat(color));
        linear.mul(linear);
        float brightest = linear.get(linear.maxComponent());
        return brightest > 0 ? linear.div(brightest).lerp(WARM_LAMP, 0.5f) : WARM_LAMP;
    }
}
