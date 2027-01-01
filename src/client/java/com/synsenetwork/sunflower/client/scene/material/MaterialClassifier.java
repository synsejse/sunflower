package com.synsenetwork.sunflower.client.scene.material;

import com.synsenetwork.sunflower.Sunflower;
import com.synsenetwork.sunflower.client.data.SurfaceMaterial;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Knows which {@link SurfaceMaterial} blocks, entities and items are made of, from {@code block.properties}, {@code
 * entity.properties} and {@code item.properties}. Those of mods are {@link ModMaterials guessed}.
 *
 * <p>Blocks may be looked up from any thread, the rest only from the render thread.
 */
public final class MaterialClassifier {
    private static final String RESOURCES = "/assets/sunflower/materials/";
    private static final String EQUIPMENT_TEXTURES = "textures/entity/equipment/";
    /** Of those, the folders of what may be armour of metal, rather than wings, saddles, harnesses or carpets. */
    private static final Pattern ARMOUR_TEXTURES =
            Pattern.compile(EQUIPMENT_TEXTURES + "(humanoid|horse_body|nautilus_body).*");
    /** Armour is only listed as items, so its textures go by one piece of each set. */
    private static final Map<String, String> EQUIPMENT_ITEMS = Map.of(
            "iron", "iron_chestplate",
            "chainmail", "chainmail_chestplate",
            "gold", "golden_chestplate",
            "diamond", "diamond_chestplate",
            "netherite", "netherite_chestplate",
            "copper", "copper_chestplate",
            "turtle_scute", "turtle_helmet",
            "leather", "leather_chestplate");

    private final ModMaterials ofMods = new ModMaterials();
    /** Indexed by {@link Block#getId}. */
    private final SurfaceMaterial[] blockStates = new SurfaceMaterial[Block.BLOCK_STATE_REGISTRY.size()];
    private final Map<EntityType<?>, SurfaceMaterial> entities = new HashMap<>();
    private final Map<Identifier, SurfaceMaterial> items = new HashMap<>();
    private final Map<Identifier, SurfaceMaterial> sprites = new HashMap<>();

    public MaterialClassifier() {
        for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
            this.blockStates[Block.getId(state)] = this.ofMods.ofBlock(state);
        }
        this.read("block", this::addBlock);
        this.read("entity", (name, material) -> BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.parse(name))
                .ifPresent(type -> this.entities.putIfAbsent(type, material)));
        this.read("item", (name, material) -> this.items.putIfAbsent(Identifier.parse(name), material));
    }

    /**
     * Passes on every name in a file with its material, in order: where a name comes up twice, the first one counts.
     */
    private void read(String kind, BiConsumer<String, SurfaceMaterial> output) {
        String resource = RESOURCES + kind + ".properties";
        try (InputStream in = MaterialClassifier.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new FileNotFoundException(resource);
            }

            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (line.startsWith("#")) {
                    continue;
                }

                int equals = line.indexOf('=');
                SurfaceMaterial material = SurfaceMaterial.valueOf(line.substring(0, equals).toUpperCase(Locale.ROOT));
                for (String name : line.substring(equals + 1).split(" ")) {
                    output.accept(name, material);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @param description a block's name and what its state must be, as in {@code furnace:lit=true} */
    private void addBlock(String description, SurfaceMaterial material) {
        String[] parts = description.split(":");
        Block block = BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(parts[0])).orElse(null);
        if (block == null) {
            return;
        }

        List<String> conditions = List.of(parts).subList(1, parts.length);
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            int index = Block.getId(state);
            if (this.blockStates[index] == SurfaceMaterial.UNKNOWN && this.matches(state, conditions)) {
                this.blockStates[index] = material;
            }
        }
    }

    private boolean matches(BlockState state, List<String> conditions) {
        for (String condition : conditions) {
            int equals = condition.indexOf('=');
            Property<?> property = state.getBlock().getStateDefinition().getProperty(condition.substring(0, equals));
            if (property == null) {
                Sunflower.LOGGER.warn("Unknown condition {} for the material of {}", condition, state);
                return false;
            }
            if (!this.valueName(state, property).equals(condition.substring(equals + 1))) {
                return false;
            }
        }
        return true;
    }

    private <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    public SurfaceMaterial block(BlockState state) {
        int index = Block.getId(state);
        return index < this.blockStates.length ? this.blockStates[index] : SurfaceMaterial.UNKNOWN;
    }

    /** What its block entity renderer draws, rather than its model in the terrain. */
    public SurfaceMaterial blockEntity(BlockState state) {
        SurfaceMaterial material = this.block(state);
        if (material == SurfaceMaterial.ENCHANTING_TABLE) {
            return SurfaceMaterial.ENCHANTING_BOOK;
        }
        return material.isBlock() ? SurfaceMaterial.UNKNOWN : material;
    }

    public SurfaceMaterial entity(EntityType<?> type) {
        return this.entities.getOrDefault(type, SurfaceMaterial.UNKNOWN);
    }

    /** By the texture of one of its quads, the only trace that is left of an item when it is drawn. */
    public SurfaceMaterial sprite(Identifier sprite) {
        return this.sprites.computeIfAbsent(sprite, this::findSprite);
    }

    /** Sprites are named after blocks and items, often with something added: {@code furnace_front_on, clock_07}. */
    private SurfaceMaterial findSprite(Identifier sprite) {
        String name = sprite.getPath().substring(sprite.getPath().lastIndexOf('/') + 1);
        while (true) {
            Identifier candidate = Identifier.fromNamespaceAndPath(sprite.getNamespace(), name);
            Block block = BuiltInRegistries.BLOCK.getOptional(candidate).orElse(null);
            // Sea pickles only glow under water.
            SurfaceMaterial material = block != null
                    ? this.block(block.defaultBlockState().trySetValue(BlockStateProperties.WATERLOGGED, false))
                    : SurfaceMaterial.UNKNOWN;
            // Those of block entities are for textures of their own, which a sprite isn't from.
            if (!material.isBlock()) {
                material = this.items.getOrDefault(candidate, SurfaceMaterial.UNKNOWN);
            }

            if (material != SurfaceMaterial.UNKNOWN) {
                return material;
            }
            int suffix = name.lastIndexOf('_');
            if (suffix < 0) {
                return this.ofMods.ofItem(sprite);
            }
            name = name.substring(0, suffix);
        }
    }

    /** For armour by the texture of its model, {@link SurfaceMaterial#UNKNOWN} for any other texture. */
    public SurfaceMaterial equipment(Identifier texture) {
        if (!texture.getPath().startsWith(EQUIPMENT_TEXTURES)) {
            return SurfaceMaterial.UNKNOWN;
        }

        String file = texture.getPath().substring(texture.getPath().lastIndexOf('/') + 1);
        String name = file.replace(".png", "");
        String item = EQUIPMENT_ITEMS.getOrDefault(name, name);
        SurfaceMaterial guess = ARMOUR_TEXTURES.matcher(texture.getPath()).matches()
                ? this.ofMods.ofItem(texture.withPath(name + "_chestplate"))
                : SurfaceMaterial.UNKNOWN;
        return this.items.getOrDefault(Identifier.withDefaultNamespace(item), guess);
    }
}
