package com.synsenetwork.sunflower.client.natives;

import com.synsenetwork.sunflower.Sunflower;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.system.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The vendors' libraries that a jar built for one system carries under {@code natives/<system>}
 * ({@code build.gradle}'s {@code linuxJar} and {@code windowsJar}, from {@code nix/natives.nix}). A library can only be
 * loaded from a file, and NVIDIA's NGX looks for its features next to itself, so they are unpacked into the folder
 * where {@link NativeLibrary} looks. A jar without them leaves that folder to the player.
 */
public final class BundledNatives {
    /** Names the build of the folder, so that it is unpacked once, and again after an update or if a file is gone. */
    private static final String VERSION_FILE = "version";

    private final FabricLoader loader;

    public BundledNatives(FabricLoader loader) {
        this.loader = loader;
    }

    /** Before anything asks a {@link NativeLibrary} for its path. A failure costs the libraries, not the game. */
    public void unpack() {
        String system = switch (Platform.get()) {
            case LINUX -> "linux";
            case WINDOWS -> "windows";
            default -> null;
        };
        if (system == null) {
            return;
        }
        Optional<Path> bundled = this.loader.getModContainer(Sunflower.MOD_ID)
                .flatMap(mod -> mod.findPath("natives/" + system));
        if (bundled.isEmpty()) {
            return;
        }

        Path folder = this.loader.getGameDir().resolve(NativeLibrary.FOLDER);
        Path unpackedVersion = folder.resolve(VERSION_FILE);
        try {
            String version = Files.readString(bundled.get().resolve(VERSION_FILE));
            Map<String, Path> libraries = this.libraries(bundled.get());
            if (Files.isRegularFile(unpackedVersion) && Files.readString(unpackedVersion).equals(version)
                    && this.isComplete(folder, libraries.keySet())) {
                return;
            }

            // The version goes first and comes back last, so that a copy that broke off is done again.
            Files.createDirectories(folder);
            Files.deleteIfExists(unpackedVersion);
            // NGX would choose between its features of this build and those of the build before.
            for (Map.Entry<String, Path> old : this.libraries(folder).entrySet()) {
                if (!libraries.containsKey(old.getKey())) {
                    Files.delete(old.getValue());
                }
            }
            for (Map.Entry<String, Path> library : libraries.entrySet()) {
                Files.copy(library.getValue(), folder.resolve(library.getKey()), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.writeString(unpackedVersion, version);

            Sunflower.LOGGER.info("Unpacked {} libraries for {} into {}", libraries.size(), system, folder);
        } catch (IOException e) {
            Sunflower.LOGGER.warn("Can't unpack the libraries for {} into {}", system, folder, e);
        }
    }

    /** By their file names. */
    private Map<String, Path> libraries(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files
                    .filter(Files::isRegularFile)
                    .filter(file -> !file.getFileName().toString().equals(VERSION_FILE))
                    .collect(Collectors.toMap(file -> file.getFileName().toString(), Function.identity()));
        }
    }

    /**
     * Virus scanners take files away, and a crash can leave them empty. Any other size is fine: players put newer
     * versions of NVIDIA's libraries there.
     */
    private boolean isComplete(Path folder, Set<String> libraries) throws IOException {
        for (String library : libraries) {
            Path unpacked = folder.resolve(library);
            if (!Files.isRegularFile(unpacked) || Files.size(unpacked) == 0) {
                return false;
            }
        }
        return true;
    }
}
