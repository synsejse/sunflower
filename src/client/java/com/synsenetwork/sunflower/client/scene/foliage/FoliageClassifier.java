package com.synsenetwork.sunflower.client.scene.foliage;

import com.synsenetwork.sunflower.client.scene.section.LightWord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseCoralPlantTypeBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.MushroomBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.PushReaction;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Knows which blocks are foliage, as the {@code block.properties} of Complementary Unbound does. Immutable, so mesh
 * workers may share it.
 */
public final class FoliageClassifier {
    private static final List<Block> GROUNDED = List.of(
            Blocks.SHORT_GRASS, Blocks.FERN, Blocks.DEAD_BUSH, Blocks.BUSH, Blocks.RED_SHRUB,
            Blocks.SHORT_DRY_GRASS, Blocks.TALL_DRY_GRASS, Blocks.CACTUS_FLOWER,
            Blocks.OAK_SAPLING, Blocks.SPRUCE_SAPLING, Blocks.BIRCH_SAPLING, Blocks.JUNGLE_SAPLING,
            Blocks.ACACIA_SAPLING, Blocks.CHERRY_SAPLING, Blocks.DARK_OAK_SAPLING, Blocks.PALE_OAK_SAPLING,
            Blocks.POPLAR_SAPLING, Blocks.BAMBOO_SAPLING,
            Blocks.DANDELION, Blocks.GOLDEN_DANDELION, Blocks.TORCHFLOWER, Blocks.POPPY, Blocks.BLUE_ORCHID,
            Blocks.ALLIUM, Blocks.AZURE_BLUET, Blocks.RED_TULIP, Blocks.ORANGE_TULIP, Blocks.WHITE_TULIP,
            Blocks.PINK_TULIP, Blocks.OXEYE_DAISY, Blocks.CORNFLOWER, Blocks.WITHER_ROSE, Blocks.LILY_OF_THE_VALLEY,
            Blocks.OPEN_EYEBLOSSOM, Blocks.CLOSED_EYEBLOSSOM,
            Blocks.WHEAT, Blocks.CARROTS, Blocks.POTATOES, Blocks.BEETROOTS, Blocks.PUMPKIN_STEM, Blocks.MELON_STEM,
            Blocks.TORCHFLOWER_CROP, Blocks.SWEET_BERRY_BUSH,
            Blocks.NETHER_SPROUTS, Blocks.WARPED_ROOTS, Blocks.CRIMSON_ROOTS);
    private static final List<Block> TALL = List.of(
            Blocks.SUNFLOWER, Blocks.LILAC, Blocks.ROSE_BUSH, Blocks.PEONY, Blocks.TALL_GRASS, Blocks.LARGE_FERN);
    private static final List<Block> STILL = List.of(
            Blocks.ATTACHED_PUMPKIN_STEM, Blocks.ATTACHED_MELON_STEM, Blocks.MANGROVE_PROPAGULE, Blocks.SEAGRASS,
            Blocks.TALL_SEAGRASS, Blocks.KELP, Blocks.KELP_PLANT, Blocks.HANGING_ROOTS, Blocks.SUGAR_CANE,
            Blocks.SPORE_BLOSSOM, Blocks.PINK_PETALS, Blocks.WILDFLOWERS, Blocks.PITCHER_PLANT, Blocks.COBWEB,
            Blocks.CAVE_VINES, Blocks.CAVE_VINES_PLANT);
    private static final List<Block> POTTED = List.of(
            Blocks.POTTED_OAK_SAPLING, Blocks.POTTED_SPRUCE_SAPLING, Blocks.POTTED_BIRCH_SAPLING,
            Blocks.POTTED_JUNGLE_SAPLING, Blocks.POTTED_ACACIA_SAPLING, Blocks.POTTED_CHERRY_SAPLING,
            Blocks.POTTED_DARK_OAK_SAPLING, Blocks.POTTED_PALE_OAK_SAPLING, Blocks.POTTED_POPLAR_SAPLING,
            Blocks.POTTED_MANGROVE_PROPAGULE, Blocks.POTTED_FERN, Blocks.POTTED_DEAD_BUSH,
            Blocks.POTTED_DANDELION, Blocks.POTTED_GOLDEN_DANDELION, Blocks.POTTED_TORCHFLOWER, Blocks.POTTED_POPPY,
            Blocks.POTTED_BLUE_ORCHID, Blocks.POTTED_ALLIUM, Blocks.POTTED_AZURE_BLUET, Blocks.POTTED_RED_TULIP,
            Blocks.POTTED_ORANGE_TULIP, Blocks.POTTED_WHITE_TULIP, Blocks.POTTED_PINK_TULIP,
            Blocks.POTTED_OXEYE_DAISY, Blocks.POTTED_CORNFLOWER, Blocks.POTTED_LILY_OF_THE_VALLEY,
            Blocks.POTTED_WITHER_ROSE, Blocks.POTTED_OPEN_EYEBLOSSOM, Blocks.POTTED_CLOSED_EYEBLOSSOM,
            Blocks.POTTED_CRIMSON_ROOTS, Blocks.POTTED_WARPED_ROOTS, Blocks.PITCHER_CROP);

    /**
     * The sounds of plants that stand up or hang down. Mods make many plants without the classes and tags of vanilla's,
     * so only the sound tells them from crystals, torches and hooks.
     */
    private static final Set<SoundType> PLANT_SOUNDS = Set.of(
            SoundType.GRASS, SoundType.WET_GRASS, SoundType.CROP, SoundType.HARD_CROP, SoundType.SWEET_BERRY_BUSH,
            SoundType.RED_SHRUB, SoundType.CHERRY_SAPLING, SoundType.BAMBOO_SAPLING, SoundType.ROOTS,
            SoundType.HANGING_ROOTS, SoundType.NETHER_SPROUTS, SoundType.CACTUS_FLOWER, SoundType.SPORE_BLOSSOM,
            SoundType.VINE, SoundType.CAVE_VINES, SoundType.WEEPING_VINES, SoundType.TWISTING_VINES,
            SoundType.MOSS_CARPET);

    private final Map<Block, FoliageType> types = new IdentityHashMap<>();

    /** Looks at the whole block registry, so mods must have filled it. */
    public FoliageClassifier() {
        for (Block block : BuiltInRegistries.BLOCK) {
            FoliageType type = this.typeByClass(block);
            if (type != null) {
                this.types.put(block, type);
            }
        }

        GROUNDED.forEach(block -> this.types.put(block, FoliageType.GROUNDED));
        TALL.forEach(block -> this.types.put(block, FoliageType.GROUNDED));
        STILL.forEach(block -> this.types.put(block, FoliageType.STILL));
        POTTED.forEach(block -> this.types.put(block, FoliageType.POTTED));
        this.types.put(Blocks.BAMBOO, FoliageType.BAMBOO);
        this.types.put(Blocks.FIREFLY_BUSH, FoliageType.FIREFLY_BUSH);
        this.types.put(Blocks.LILY_PAD, FoliageType.STILL_LEAVES);
        this.types.put(Blocks.FROGSPAWN, FoliageType.STILL_LEAVES);
        this.types.put(Blocks.VINE, FoliageType.VINE);
        this.types.put(Blocks.PALE_HANGING_MOSS, FoliageType.VINE);
        this.types.put(Blocks.WEEPING_VINES, FoliageType.NETHER_VINE);
        this.types.put(Blocks.WEEPING_VINES_PLANT, FoliageType.NETHER_VINE);
        this.types.put(Blocks.TWISTING_VINES, FoliageType.NETHER_VINE);
        this.types.put(Blocks.TWISTING_VINES_PLANT, FoliageType.NETHER_VINE);
    }

    /** For what isn't in the lists above: leaves, and all plants of mods. */
    private @Nullable FoliageType typeByClass(Block block) {
        if (block instanceof LeavesBlock) {
            return FoliageType.LEAVES;
        }
        if (BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals(Identifier.DEFAULT_NAMESPACE)) {
            return null;
        }

        return switch (block) {
            case VineBlock _ -> FoliageType.VINE;
            case FlowerPotBlock _ -> FoliageType.POTTED;
            case FlowerBedBlock _ -> FoliageType.STILL;
            case BaseCoralPlantTypeBlock _, MushroomBlock _, MultifaceBlock _ -> null;
            default -> this.typeBySound(block);
        };
    }

    /** Whatever gives way to a piston may be a plant, unless it hides what is behind it. */
    private @Nullable FoliageType typeBySound(Block block) {
        BlockState state = block.defaultBlockState();
        if (state.getPistonPushReaction() != PushReaction.POPPED || state.canOcclude()) {
            return null;
        }

        SoundType sound = state.getSoundType();
        if (sound == SoundType.COBWEB) {
            return FoliageType.STILL;
        }
        if (sound == SoundType.LILY_PAD) {
            return FoliageType.STILL_LEAVES;
        }
        if (!PLANT_SOUNDS.contains(sound)) {
            return null;
        }

        // Vanilla asks blocks with a fixed shape for it in the same way. Others may need a real world.
        boolean isWalkable = block.hasDynamicShape()
                || state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
        // Bushes, brambles and leaves on water carry whoever steps on them, so they don't sway either.
        return isWalkable ? FoliageType.WILD : FoliageType.STILL_LEAVES;
    }

    /** {@code null} for everything that isn't foliage. */
    @Nullable FoliageType classify(BlockState state) {
        FoliageType type = this.types.get(state.getBlock());
        if (type == FoliageType.GROUNDED && state.getBlock() instanceof DoublePlantBlock
                && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER) {
            return FoliageType.UPPER_HALF;
        }
        if (type == FoliageType.LEAVES && state.getValue(LeavesBlock.WATERLOGGED)) {
            return FoliageType.STILL_LEAVES;
        }
        if (type == FoliageType.WILD && !state.getFluidState().isEmpty()) {
            return FoliageType.STILL;
        }
        return type;
    }

    /**
     * How the vertices of a block that stand still take light, in the bits of the light word that {@link FoliageMesher}
     * marks, or 0 for what isn't foliage. For distant terrain, which never moves in the wind.
     */
    public int stillShading(BlockState state) {
        FoliageType type = this.classify(state);
        return type != null ? type.shading.ordinal() << LightWord.SHADING_SHIFT : 0;
    }
}
