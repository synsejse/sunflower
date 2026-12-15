package com.synsenetwork.sunflower.client.scene;

import com.synsenetwork.sunflower.Sunflower;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ObjIntConsumer;

/**
 * Sorts blocks, entities and items into the materials of {@code ipbr.slang}, by the IDs that Complementary Shaders gives
 * them in its {@code block.properties}, {@code entity.properties} and {@code item.properties}. IDs fit 16 bits; 0 stands
 * for everything it doesn't know.
 *
 * <p>Blocks may be looked up from any thread, the rest only from the render thread.
 */
public final class MaterialClassifier {
    public static final int UNKNOWN = 0;

    private static final String RESOURCES = "/assets/sunflower/materials/";
    private static final int FIRST_BLOCK = 10000;
    private static final int ENCHANTING_TABLE = 10548;
    /** The table's book, which shares the ID of the table in Complementary Shaders. */
    private static final int ENCHANTING_TABLE_BOOK = 5052;

    private static final String EQUIPMENT_TEXTURES = "textures/entity/equipment/";
    /** Armour has IDs as an item only, so its textures go by one piece of each set. */
    private static final Map<String, String> EQUIPMENT_ITEMS = Map.of(
            "iron", "iron_chestplate",
            "chainmail", "chainmail_chestplate",
            "gold", "golden_chestplate",
            "diamond", "diamond_chestplate",
            "netherite", "netherite_chestplate",
            "copper", "copper_chestplate",
            "turtle_scute", "turtle_helmet",
            "leather", "leather_chestplate");

    /** Indexed by {@link Block#getId}. */
    private final char[] blockStates = new char[Block.BLOCK_STATE_REGISTRY.size()];
    private final Object2IntMap<EntityType<?>> entities = new Object2IntOpenHashMap<>();
    private final Object2IntMap<Identifier> items = new Object2IntOpenHashMap<>();
    private final Map<Identifier, Integer> sprites = new HashMap<>();

    public MaterialClassifier() {
        this.read("block", this::addBlock);
        this.read("entity", (name, id) -> BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.parse(name))
                .ifPresent(type -> this.entities.putIfAbsent(type, id)));
        this.read("item", (name, id) -> this.items.putIfAbsent(Identifier.parse(name), id));
    }

    /** Passes on every name in a file with its ID, in order: where a name comes up twice, the first one counts. */
    private void read(String kind, ObjIntConsumer<String> output) {
        String resource = RESOURCES + kind + ".properties";
        try (var in = MaterialClassifier.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new FileNotFoundException(resource);
            }

            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (line.startsWith("#")) {
                    continue;
                }

                int equals = line.indexOf('=');
                int id = Integer.parseInt(line.substring(kind.length() + 1, equals));
                for (String name : line.substring(equals + 1).split(" ")) {
                    output.accept(name, id);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @param description a block's name and what its state must be, as in {@code furnace:lit=true} */
    private void addBlock(String description, int id) {
        String[] parts = description.split(":");
        Block block = BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(parts[0])).orElse(null);
        if (block == null) {
            return;
        }

        List<String> conditions = List.of(parts).subList(1, parts.length);
        for (BlockState state : block.getStateDefinition().getPossibleStates()) {
            int index = Block.getId(state);
            if (this.blockStates[index] == UNKNOWN && this.matches(state, conditions)) {
                this.blockStates[index] = (char) id;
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

    public int block(BlockState state) {
        int index = Block.getId(state);
        return index < this.blockStates.length ? this.blockStates[index] : UNKNOWN;
    }

    /** What its block entity renderer draws, rather than its model in the terrain. */
    int blockEntity(BlockState state) {
        int id = this.block(state);
        if (id == ENCHANTING_TABLE) {
            return ENCHANTING_TABLE_BOOK;
        }
        return id < FIRST_BLOCK ? id : UNKNOWN;
    }

    int entity(EntityType<?> type) {
        return this.entities.getInt(type);
    }

    /** By the texture of one of its quads, the only trace that is left of an item when it is drawn. */
    int sprite(Identifier sprite) {
        return this.sprites.computeIfAbsent(sprite, this::findSprite);
    }

    /** Sprites are named after blocks and items, often with something added: {@code furnace_front_on, clock_07}. */
    private int findSprite(Identifier sprite) {
        String name = sprite.getPath().substring(sprite.getPath().lastIndexOf('/') + 1);
        while (true) {
            Identifier candidate = Identifier.fromNamespaceAndPath(sprite.getNamespace(), name);
            Block block = BuiltInRegistries.BLOCK.getOptional(candidate).orElse(null);
            int id = block != null ? this.block(block.defaultBlockState()) : UNKNOWN;
            // Those of block entities are for textures of their own, which a sprite isn't from.
            if (id < FIRST_BLOCK) {
                id = this.items.getInt(candidate);
            }

            int suffix = name.lastIndexOf('_');
            if (id != UNKNOWN || suffix < 0) {
                return id;
            }
            name = name.substring(0, suffix);
        }
    }

    /** For armour by the texture of its model, {@link #UNKNOWN} for any other texture. */
    int equipment(Identifier texture) {
        if (!texture.getPath().startsWith(EQUIPMENT_TEXTURES)) {
            return UNKNOWN;
        }

        String file = texture.getPath().substring(texture.getPath().lastIndexOf('/') + 1);
        String item = EQUIPMENT_ITEMS.get(file.replace(".png", ""));
        return item != null ? this.items.getInt(Identifier.withDefaultNamespace(item)) : UNKNOWN;
    }
}
