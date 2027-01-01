package com.synsenetwork.sunflower.client.scene.material;

import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

/**
 * Guesses what the blocks and items of mods are made of, which no list names, by how they sound and what they are
 * called. Only picks materials that suit any color, as vanilla's are often made for the colors of one texture.
 */
final class ModMaterials {
    private static final SurfaceMaterial ROUGH_ROCK = SurfaceMaterial.DIORITE;
    private static final SurfaceMaterial SMOOTH_ROCK = SurfaceMaterial.POLISHED_DIORITE;
    private static final SurfaceMaterial WOOD = SurfaceMaterial.PALE_OAK_PLANKS;

    /** Everything else is matte, as earth, plants and cloth are. */
    private static final Map<SoundType, SurfaceMaterial> BY_SOUND = Map.ofEntries(
            entry(SoundType.STONE, ROUGH_ROCK),
            entry(SoundType.GRAVEL, ROUGH_ROCK),
            entry(SoundType.NETHERRACK, ROUGH_ROCK),
            entry(SoundType.NETHER_ORE, ROUGH_ROCK),
            entry(SoundType.BASALT, ROUGH_ROCK),
            entry(SoundType.TUFF, ROUGH_ROCK),
            entry(SoundType.CALCITE, ROUGH_ROCK),
            entry(SoundType.DRIPSTONE_BLOCK, ROUGH_ROCK),
            entry(SoundType.POINTED_DRIPSTONE, ROUGH_ROCK),
            entry(SoundType.SULFUR, ROUGH_ROCK),
            entry(SoundType.CINNABAR, ROUGH_ROCK),
            entry(SoundType.BONE_BLOCK, ROUGH_ROCK),
            entry(SoundType.DEEPSLATE, SurfaceMaterial.DEEPSLATE),
            entry(SoundType.POLISHED_DEEPSLATE, SurfaceMaterial.DEEPSLATE),
            entry(SoundType.DEEPSLATE_BRICKS, SurfaceMaterial.DEEPSLATE),
            entry(SoundType.DEEPSLATE_TILES, SurfaceMaterial.DEEPSLATE),
            entry(SoundType.NETHER_BRICKS, SMOOTH_ROCK),
            entry(SoundType.TUFF_BRICKS, SMOOTH_ROCK),
            entry(SoundType.POLISHED_TUFF, SMOOTH_ROCK),
            entry(SoundType.WOOD, WOOD),
            entry(SoundType.NETHER_WOOD, WOOD),
            entry(SoundType.CHERRY_WOOD, WOOD),
            entry(SoundType.BAMBOO_WOOD, WOOD),
            entry(SoundType.STEM, WOOD),
            entry(SoundType.LADDER, WOOD),
            entry(SoundType.METAL, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.IRON, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.COPPER, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.ANVIL, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.CHAIN, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.LANTERN, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.NETHERITE_BLOCK, SurfaceMaterial.OTHER_METAL),
            entry(SoundType.AMETHYST, SurfaceMaterial.AMETHYST_BLOCK),
            entry(SoundType.AMETHYST_CLUSTER, SurfaceMaterial.AMETHYST_BLOCK),
            entry(SoundType.SAND, SurfaceMaterial.SAND),
            entry(SoundType.SNOW, SurfaceMaterial.SNOW),
            entry(SoundType.POWDER_SNOW, SurfaceMaterial.SNOW));

    /** Says that a rock was worked on. */
    private static final Set<String> SMOOTH_WORDS =
            Set.of("polished", "smooth", "cut", "brick", "bricks", "tile", "tiles", "pillar");
    private static final Set<String> METAL_ITEM_WORDS = Set.of("sword", "axe", "pickaxe", "shovel", "hoe", "spear",
            "hammer", "shears", "helmet", "chestplate", "leggings", "boots", "ingot", "nugget");
    private static final Set<String> OTHER_ITEM_WORDS =
            Set.of("wood", "wooden", "stone", "flint", "bone", "leather", "wool", "cloth", "elytra", "smithing");

    /** {@link SurfaceMaterial#UNKNOWN} for vanilla's own, and for lamps, as nothing else glows by its light level. */
    SurfaceMaterial ofBlock(BlockState state) {
        Identifier name = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (this.isVanilla(name) || state.getLightEmission() > 0) {
            return SurfaceMaterial.UNKNOWN;
        }

        List<String> words = this.words(name);
        if (words.contains("ore")) {
            return SurfaceMaterial.OTHER_ORE;
        }
        // Glass can be named after either, too.
        if (state.canOcclude() && words.contains("obsidian")) {
            return SurfaceMaterial.OBSIDIAN;
        }
        if (state.canOcclude() && words.contains("ice")) {
            return SurfaceMaterial.PACKED_ICE;
        }

        SurfaceMaterial material = BY_SOUND.getOrDefault(state.getSoundType(), SurfaceMaterial.PLAIN_BLOCK);
        boolean isWorked = words.stream().anyMatch(SMOOTH_WORDS::contains);
        return material == ROUGH_ROCK && isWorked ? SMOOTH_ROCK : material;
    }

    /** {@link SurfaceMaterial#UNKNOWN} for vanilla's own, and for everything but tools, armour and what they take. */
    SurfaceMaterial ofItem(Identifier name) {
        List<String> words = this.words(name);
        boolean isMetal = words.stream().anyMatch(METAL_ITEM_WORDS::contains)
                && words.stream().noneMatch(OTHER_ITEM_WORDS::contains);
        return isMetal && !this.isVanilla(name) ? SurfaceMaterial.OTHER_TOOL : SurfaceMaterial.UNKNOWN;
    }

    private boolean isVanilla(Identifier name) {
        return name.getNamespace().equals(Identifier.DEFAULT_NAMESPACE);
    }

    private List<String> words(Identifier name) {
        return Arrays.asList(name.getPath().split("[_/]"));
    }
}
