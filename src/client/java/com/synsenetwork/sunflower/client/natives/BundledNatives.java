package com.synsenetwork.sunflower.client.natives;

import com.synsenetwork.sunflower.Sunflower;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.system.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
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
    /** Names the build of the folder, so that it is unpacked once, and again after an update. */
    private static final String VERSION_FILE = "version";
    /** On Linux, NVIDIA puts the version of a library after this. */
    private static final String LINUX_SUFFIX = ".so";
    /** What is being copied. A copy that broke off must not pass for a library. */
    private static final String UNFINISHED_FILE = "unfinished";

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
            boolean isUpdate =
                    !Files.isRegularFile(unpackedVersion) || !Files.readString(unpackedVersion).equals(version);
            if (isUpdate) {
                Files.createDirectories(folder);
                // From here on they are a mixture of two builds, and belong to neither if the update breaks off.
                Files.deleteIfExists(unpackedVersion);
                // NGX would choose between its features of this build and those of the build before.
                for (Map.Entry<String, Path> old : this.libraries(folder).entrySet()) {
                    if (!libraries.containsKey(old.getKey())) {
                        Files.delete(old.getValue());
                    }
                }
            } else {
                Set<String> present = this.present(folder);
                libraries.keySet().removeIf(library -> present.contains(this.withoutVersion(library)));
                if (libraries.isEmpty()) {
                    return;
                }
            }

            for (Map.Entry<String, Path> library : libraries.entrySet()) {
                Path unfinished = folder.resolve(UNFINISHED_FILE);
                Files.copy(library.getValue(), unfinished, StandardCopyOption.REPLACE_EXISTING);
                Files.move(unfinished, folder.resolve(library.getKey()), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.writeString(unpackedVersion, version);

            Sunflower.LOGGER.info("Unpacked {} into {}", String.join(", ", libraries.keySet()), folder);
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
     * The names without versions of what is in the folder. Virus scanners take files away, and a crash can leave them
     * empty. Any other size and any version is fine: players put newer ones of NVIDIA's libraries there.
     */
    private Set<String> present(Path folder) throws IOException {
        Set<String> present = new HashSet<>();
        for (Map.Entry<String, Path> library : this.libraries(folder).entrySet()) {
            if (Files.size(library.getValue()) > 0) {
                present.add(this.withoutVersion(library.getKey()));
            }
        }
        return present;
    }

    private String withoutVersion(String library) {
        int suffix = library.indexOf(LINUX_SUFFIX + ".");
        return suffix < 0 ? library : library.substring(0, suffix + LINUX_SUFFIX.length());
    }
}
