package com.synsenetwork.sunflower.client.natives;

import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.Platform;

import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.function.Function;

/**
 * A library of a GPU vendor that the game calls through {@code java.lang.foreign}, and where it is looked for: as the
 * file for this system in the folder that {@code -Dsunflower.natives} or else {@code SUNFLOWER_NATIVES} names, or
 * without either in the game's folder {@code sunflower/natives}. {@code nix/natives.nix} builds a folder for each
 * system: {@code shell.nix} sets the variable to the one for Linux, from which {@code build.gradle} sets the property,
 * and a jar that was built for a system fills the game's folder from its own ({@link BundledNatives}).
 *
 * @param name        what it is, for messages
 * @param linuxFile   {@code null} if there is none for Linux
 * @param windowsFile the same for Windows
 */
public record NativeLibrary(String name, @Nullable String linuxFile, @Nullable String windowsFile) {
    /** In the game's folder. */
    static final String FOLDER = "sunflower/natives";
    private static final String FOLDER_PROPERTY = "sunflower.natives";
    private static final String FOLDER_VARIABLE = "SUNFLOWER_NATIVES";

    /**
     * Loads it and hands its functions to what calls them. It stays loaded until the game exits.
     *
     * @throws IllegalStateException if it is missing, can't be loaded, or lacks a function that {@code binding} looks
     *                               up
     */
    public <T> T bind(Function<SymbolLookup, T> binding) {
        Path path = this.path();
        try {
            return binding.apply(SymbolLookup.libraryLookup(path, Arena.global()));
        } catch (IllegalArgumentException | NoSuchElementException e) {
            throw new IllegalStateException("Can't use " + this.name + " from " + path, e);
        }
    }

    public Path folder() {
        String given = System.getProperty(FOLDER_PROPERTY, System.getenv(FOLDER_VARIABLE));
        return given != null ? Path.of(given) : FabricLoader.getInstance().getGameDir().resolve(FOLDER);
    }

    /** @throws IllegalStateException if there is none for this system, or the folder lacks it */
    public Path path() {
        String file = switch (Platform.get()) {
            case LINUX -> this.linuxFile;
            case WINDOWS -> this.windowsFile;
            default -> null;
        };
        if (file == null) {
            throw new IllegalStateException("There is no " + this.name + " for this system");
        }

        Path folder = this.folder();
        Path path = folder.resolve(file);
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException(this.name + " is missing: its file " + file + " belongs in " + folder);
        }
        return path;
    }
}
