# <img src="src/main/resources/assets/sunflower/icon.png" width="32" height="32" alt="" align="absmiddle"> Sunflower

A hardware ray-traced world renderer for Minecraft 26.3 (Fabric), built on Minecraft's native Vulkan 1.2 backend with
Slang shaders. Requires a GPU and driver supporting `VK_KHR_ray_query` and `VK_KHR_acceleration_structure`.

Sunflower traces primary rays, sun shadows, the light of emissive blocks, indirect light, and reflections directly
against vanilla's terrain buffers, then writes color and reverse-Z depth back to vanilla's main target so block
outlines, first-person hand, and HUD draw on top. See [docs/features.md](docs/features.md) and
[docs/limitations.md](docs/limitations.md) for current coverage.

| Key | Action |
| --- | --- |
| F7 | switch between ray tracing and vanilla's renderer |
| F10 | reload the shaders after `./gradlew compileShaders` |

## Setup

Run inside `nix-shell` (or `nix develop`), then `./gradlew build` or `./gradlew runClient`.

Options for `runClient` and `runClientGameTest`:

| Option | Effect |
| --- | --- |
| `-Psunflower.validation` | Vulkan validation layers with synchronization validation |
| `-Psunflower.mute` | no sound (always on for `runClientGameTest`) |
| `-Psunflower.profile` | logs the GPU time of each pass |
| `-Psunflower.benchmark` | `runClientGameTest` only measures GPU times, at 1920×1080 |
| `-Psunflower.world=<name>` | `runClient` opens this save directly |

`scripts/headless.sh <command>` runs a command without opening a window on the desktop. `./gradlew runClientGameTest`
renders a temporary world and saves screenshots to `build/sunflower-m1/`.

## Documentation

- [Implemented features](docs/features.md)
- [Architecture](docs/architecture.md)
- [Current limitations](docs/limitations.md)

## License

Available under the CC0-1.0 license.
