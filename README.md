# <img src="src/main/resources/assets/sunflower/icon.png" width="32" height="32" alt="" align="absmiddle"> Sunflower

A hardware ray-traced world renderer for Minecraft 26.3 (Fabric), built on Minecraft's native Vulkan backend with
Slang shaders. Requires a GPU and driver supporting `VK_KHR_ray_query` and `VK_KHR_acceleration_structure`.

Sunflower traces primary rays, sun shadows, the light of emissive blocks, indirect light, and reflections directly
against vanilla's terrain buffers, then writes color and reverse-Z depth back to vanilla's main target so block
outlines, first-person hand, and HUD draw on top. See [docs/features.md](docs/features.md) and
[docs/limitations.md](docs/limitations.md) for current coverage.

| Key | Action |
| --- | --- |
| F7 | switch between ray tracing and vanilla's renderer |
| F8 | switch the frame warp on and off |
| F9 | open Sunflower settings and profiles |
| F10 | reload the shaders after `./gradlew compileShaders` |

## Setup

Run inside `nix-shell` (or `nix develop`), then `./gradlew build` or `./gradlew runClient`. The shell also builds NVIDIA NRD, which takes the noise out of the light.

For distant terrain, use `./gradlew runClient -Psunflower.voxy` and enable **F9 → Performance → Scene → Distant Terrain**.
Set **Distant Terrain Radius** in the same group (8–256 chunks from the camera, default 64). Vanilla controls the full-detail range.
Explore with it enabled to fill Voxy's local cache. The test `-Psunflower.scenes=distant_terrain` uses a temporary world and cache.

For a separate Minecraft installation, `./gradlew voxyStorage` prepares
`build/voxy/voxy-storage-0.2.21-beta.jar` locally from [Voxy 0.2.21-beta](https://modrinth.com/mod/voxy/version/5tsTC1sY).
Use this companion alongside Sunflower. Leave the regular Voxy client and Sodium out of that instance.
Voxy's client forces OpenGL, and Sunflower uses vanilla's Vulkan chunk meshes. Sunflower ships without Voxy.

Options for `runClient` and `runClientGameTest`:

| Option | Effect |
| --- | --- |
| `-Psunflower.validation` | Vulkan validation layers with synchronization validation |
| `-Psunflower.mute` | no sound (always on for `runClientGameTest`) |
| `-Psunflower.voxy` | load the Voxy storage companion in the development client |
| `-Psunflower.profile` | logs the GPU time of each pass |
| `-Psunflower.benchmark` | `runClientGameTest` only measures GPU times, at 1920×1080 |
| `-Psunflower.scenes=<a,b>` | `runClientGameTest` only renders these groups of scenes |
| `-Psunflower.world=<name>` | `runClient` opens this save directly |

`scripts/headless.sh <command>` runs a command without opening a window on the desktop. `./gradlew runClientGameTest`
renders a temporary world and saves screenshots to `build/sunflower-m1/`.

## Documentation

- [Implemented features](docs/features.md)
- [Architecture](docs/architecture.md)
- [Current limitations](docs/limitations.md)
- [Visual roadmap](docs/visual-todo.md)

## License

Available under the CC0-1.0 license, except for these parts:

- **Mozilla Public License 2.0**: `src/client/shaders/geometry/anisotropic.slang`, which follows the anisotropic filter of
  Complementary Shaders. Its header has the notice.
- **[Complementary Shaders](https://www.complementary.dev) by EminGT**: the images `noise.png` and `cloud-water.png`, the
  lists in `materials/*.properties`, and the formulas and constants that the shaders name as Complementary's. These
  belong to their author, are not under CC0, and **must not be redistributed**, neither by themselves nor in
  builds of this mod.
