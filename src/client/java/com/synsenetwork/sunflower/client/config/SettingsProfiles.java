package com.synsenetwork.sunflower.client.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.synsenetwork.sunflower.Sunflower;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.gui.controllers.slider.ISliderController;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Settings as text, kept in files under a name or passed through the clipboard. Taking a profile sets YACL's
 * pending values, so Save and Cancel treat it as they treat edits made by hand.
 */
final class SettingsProfiles {
    private static final String FORMAT = "sunflower-1";
    private static final int MAX_LENGTH = 32_768;
    static final int MAX_NAME_LENGTH = 32;
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_ -]{1," + MAX_NAME_LENGTH + "}");
    private static final String FILE_PREFIX = "profile-";
    private static final String FILE_SUFFIX = ".json";

    private final Map<String, Option<?>> options;
    private final Path directory = FabricLoader.getInstance().getConfigDir().resolve("sunflower/profiles");

    SettingsProfiles(Map<String, Option<?>> options) {
        this.options = options;
    }

    List<String> names() throws IOException {
        if (!Files.isDirectory(this.directory)) {
            return List.of();
        }

        try (Stream<Path> files = Files.list(this.directory)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.startsWith(FILE_PREFIX) && name.endsWith(FILE_SUFFIX))
                    .map(name -> name.substring(FILE_PREFIX.length(), name.length() - FILE_SUFFIX.length()))
                    .filter(NAME.asMatchPredicate())
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        }
    }

    /** Never replaces a profile, which {@link java.nio.file.FileAlreadyExistsException} says. */
    void save(String name) throws IOException {
        Files.createDirectories(this.directory);
        Path path = Files.createFile(this.file(name));
        try {
            Files.writeString(path, this.exportSettings());
        } catch (IOException e) {
            // On a full disk, what is there of it would keep the name.
            Files.deleteIfExists(path);
            throw e;
        }
    }

    void load(String name) throws IOException {
        Path path = this.file(name);
        if (Files.size(path) > MAX_LENGTH) {
            throw new IllegalArgumentException("Profile too large");
        }

        this.apply(Files.readString(path));
    }

    String exportSettings() {
        JsonObject settings = new JsonObject();
        this.options.forEach((key, option) -> {
            switch (option.pendingValue()) {
                case Color color -> settings.addProperty(key, color.getRGB());
                case Enum<?> choice -> settings.addProperty(key, choice.name());
                case Boolean enabled -> settings.addProperty(key, enabled);
                case Number value -> settings.addProperty(key, value);
                default -> throw new IllegalStateException("Unsupported setting " + key);
            }
        });

        JsonObject profile = new JsonObject();
        profile.addProperty("format", FORMAT);
        profile.add("settings", settings);
        return profile.toString();
    }

    /**
     * Leaves out settings and choices that this version doesn't have.
     *
     * @throws IllegalArgumentException for text that is no profile, before any setting has changed
     */
    void apply(String text) {
        if (text.isBlank() || text.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Invalid profile length");
        }

        List<Runnable> changes = new ArrayList<>();
        try {
            if (!(JsonParser.parseString(text) instanceof JsonObject profile)
                    || !new JsonPrimitive(FORMAT).equals(profile.get("format"))
                    || !(profile.get("settings") instanceof JsonObject settings)
                    || settings.size() == 0) {
                throw new IllegalArgumentException("Invalid profile");
            }

            for (Map.Entry<String, JsonElement> entry : settings.entrySet()) {
                Option<?> option = this.options.get(entry.getKey());
                if (option == null) {
                    Sunflower.LOGGER.warn("The profile has a setting that doesn't exist: {}", entry.getKey());
                    continue;
                }
                if (!(entry.getValue() instanceof JsonPrimitive value)) {
                    throw new IllegalArgumentException("Invalid setting");
                }
                Object decoded = this.decode(option, value);
                if (decoded == null) {
                    Sunflower.LOGGER.warn("The profile sets {} to {}, which doesn't exist", entry.getKey(), value);
                    continue;
                }
                changes.add(this.change(option, decoded));
            }
        } catch (JsonParseException | ArithmeticException e) {
            throw new IllegalArgumentException("Malformed profile", e);
        }

        changes.forEach(Runnable::run);
    }

    private Path file(String name) {
        if (name.isBlank() || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid profile name");
        }
        return this.directory.resolve(FILE_PREFIX + name + FILE_SUFFIX);
    }

    /**
     * Reads a value as the type that the option has now. Numbers end where their slider does.
     *
     * @return {@code null} for a choice that doesn't exist
     */
    private @Nullable Object decode(Option<?> option, JsonPrimitive value) {
        return switch (option.pendingValue()) {
            case Boolean ignored when value.isBoolean() -> value.getAsBoolean();
            case Color ignored when value.isNumber() -> new Color(value.getAsBigDecimal().intValueExact(), true);
            case Enum<?> choice when value.isString() -> Arrays.stream(choice.getDeclaringClass().getEnumConstants())
                    .filter(constant -> constant.name().equals(value.getAsString()))
                    .findFirst()
                    .orElse(null);
            case Integer ignored when value.isNumber() && option.controller() instanceof ISliderController<?> slider ->
                    (int) Math.clamp(value.getAsDouble(), slider.min(), slider.max());
            case Float ignored when value.isNumber() && option.controller() instanceof ISliderController<?> slider ->
                    (float) Math.clamp(value.getAsDouble(), slider.min(), slider.max());
            // The only number that is not on a slider is the texture filter, which cycles through its levels.
            case Integer ignored when value.isNumber() -> {
                int level = value.getAsBigDecimal().intValueExact();
                yield SunflowerConfig.ANISOTROPY_LEVELS.contains(level) ? level : null;
            }
            default -> throw new IllegalArgumentException("Invalid option value");
        };
    }

    @SuppressWarnings("unchecked") // decode returns the type of this option's pending value.
    private <T> Runnable change(Option<T> option, Object value) {
        return () -> option.requestSet((T) value);
    }
}
