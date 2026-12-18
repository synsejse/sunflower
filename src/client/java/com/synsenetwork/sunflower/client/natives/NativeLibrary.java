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
 * A library of a GPU vendor that the game calls through {@code java.lang.foreign}, and where it is looked for: at the
 * path of a system property, else at that of an environment variable, else as the file for this system in the game's
 * folder {@code sunflower/natives}. {@code shell.nix} builds what there is for Linux and sets the variables, from which
 * {@code build.gradle} sets the properties. Players put the files into the folder.
 *
 * @param name        what it is, for messages
 * @param linuxFile   {@code null} if there is none for Linux
 * @param windowsFile the same for Windows
 */
public record NativeLibrary(String name, String pathProperty, String pathVariable, @Nullable String linuxFile,
                            @Nullable String windowsFile) {
    private static final String FOLDER = "sunflower/natives";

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

    /** @throws IllegalStateException if it is in none of the places */
    public Path path() {
        String given = System.getProperty(this.pathProperty, System.getenv(this.pathVariable));
        if (given != null) {
            return Path.of(given);
        }

        String file = switch (Platform.get()) {
            case LINUX -> this.linuxFile;
            case WINDOWS -> this.windowsFile;
            default -> null;
        };
        if (file == null) {
            throw new IllegalStateException("There is no " + this.name + " for this system");
        }

        Path inFolder = FabricLoader.getInstance().getGameDir().resolve(FOLDER).resolve(file);
        if (!Files.isRegularFile(inFolder)) {
            throw new IllegalStateException(this.name + " is neither at -D" + this.pathProperty + " nor at "
                    + this.pathVariable + ", and " + inFolder + " is missing");
        }
        return inFolder;
    }
}
