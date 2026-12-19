package com.synsenetwork.sunflower.client.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.gui.controllers.slider.ISliderController;
import net.fabricmc.loader.api.FabricLoader;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Profiles go through YACL's pending values so Save and Cancel work just as for manual edits. */
final class SettingsProfiles {
    private static final String FORMAT = "sunflower-1";
    private static final int MAX_LENGTH = 32_768;
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_ -]{1,32}");

    private final Map<String, Option<?>> options;
    private final Path directory = FabricLoader.getInstance().getConfigDir().resolve("sunflower/profiles");

    SettingsProfiles(Map<String, Option<?>> options) {
        this.options = options;
    }

    List<String> names() throws IOException {
        if (!Files.isDirectory(this.directory)) {
            return List.of();
        }

        try (var files = Files.list(this.directory)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.startsWith("profile-") && name.endsWith(".json"))
                    .map(name -> name.substring("profile-".length(), name.length() - ".json".length()))
                    .filter(NAME.asMatchPredicate())
                    .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
    }

    private Path file(String name) {
        if (name.isBlank() || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid profile name");
        }
        return this.directory.resolve("profile-" + name + ".json");
    }

    void save(String name) throws IOException {
        Files.createDirectories(this.directory);
        Files.writeString(this.file(name), this.exportSettings(), StandardOpenOption.CREATE_NEW);
    }

    void load(String name) throws IOException {
        Path path = this.file(name);
        if (Files.size(path) > MAX_LENGTH) {
            throw new IllegalArgumentException("Profile too large");
        }
        this.apply(Files.readString(path));
    }

    String exportSettings() {
        var settings = new JsonObject();
        this.options.forEach((key, option) -> {
            switch (option.pendingValue()) {
                case Color color -> settings.addProperty(key, color.getRGB());
                case Enum<?> choice -> settings.addProperty(key, choice.name());
                case Boolean enabled -> settings.addProperty(key, enabled);
                case Number value -> settings.addProperty(key, value);
                default -> throw new IllegalStateException("Unsupported setting " + key);
            }
        });
        var profile = new JsonObject();
        profile.addProperty("format", FORMAT);
        profile.add("settings", settings);
        return profile.toString();
    }

    void apply(String text) {
        if (text.isBlank() || text.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Invalid profile length");
        }

        var changes = new ArrayList<Runnable>();
        try {
            var profile = JsonParser.parseString(text);
            if (!profile.isJsonObject() || !new JsonPrimitive(FORMAT).equals(profile.getAsJsonObject().get("format"))
                    || !(profile.getAsJsonObject().get("settings") instanceof JsonObject settings)
                    || settings.size() == 0) {
                throw new IllegalArgumentException("Invalid profile");
            }

            // Decode everything before changing even one live toggle.
            for (var entry : settings.entrySet()) {
                var option = this.options.get(entry.getKey());
                if (option == null || !(entry.getValue() instanceof JsonPrimitive value)) {
                    throw new IllegalArgumentException("Unknown or invalid setting");
                }
                changes.add(this.change(option, value));
            }
        } catch (JsonParseException | ArithmeticException e) {
            throw new IllegalArgumentException("Malformed profile", e);
        }
        changes.forEach(Runnable::run);
    }

    @SuppressWarnings("unchecked") // Each branch decodes the concrete type of this option's pending value.
    private <T> Runnable change(Option<T> option, JsonPrimitive value) {
        Object decoded = switch (option.pendingValue()) {
            case Boolean ignored when value.isBoolean() -> value.getAsBoolean();
            case Color ignored when value.isNumber() -> new Color(value.getAsBigDecimal().intValueExact(), true);
            case Enum<?> choice when value.isString() -> {
                Object match = null;
                for (var constant : choice.getDeclaringClass().getEnumConstants()) {
                    if (constant.name().equals(value.getAsString())) {
                        match = constant;
                        break;
                    }
                }
                yield match;
            }
            case Integer ignored when value.isNumber() -> value.getAsBigDecimal().intValueExact();
            case Float ignored when value.isNumber() -> value.getAsFloat();
            default -> null;
        };
        if (decoded == null) {
            throw new IllegalArgumentException("Invalid option value");
        }
        if (decoded instanceof Number number) {
            double n = number.doubleValue();
            if (option.controller() instanceof ISliderController<?> slider) {
                if (!Double.isFinite(n) || n < slider.min() || n > slider.max()) {
                    throw new IllegalArgumentException("Slider out of range");
                }
            } else if (!List.of(1, 2, 4, 8, SunflowerConfig.MAX_ANISOTROPY).contains(number)) {
                throw new IllegalArgumentException("Invalid texture filter");
            }
        }
        return () -> option.requestSet((T) decoded);
    }
}
