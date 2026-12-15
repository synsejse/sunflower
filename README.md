# <img src="src/main/resources/assets/sunflower/icon.png" width="32" height="32" alt="" align="absmiddle"> Sunflower

A hardware ray-traced world renderer for Minecraft 26.3 (Fabric), written in Java with Vulkan 1.2 and Slang. It needs
a GPU and driver with `VK_KHR_ray_query`; there is no raster or OpenGL fallback.

So far it traces one primary ray and one sharp sun shadow ray per pixel against the terrain, with no denoising or
accumulation. Block outline, hand and HUD are still vanilla's. Entities, block entities, particles, clouds and weather
aren't drawn yet, and only the nearest translucent layer of a pixel is.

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
| `-Psunflower.world=<name>` | `runClient` opens this save directly |

`scripts/headless.sh <command>` runs a command without opening a window on the desktop. `./gradlew runClientGameTest`
renders a temporary world and saves screenshots to `build/sunflower-m1/`.

## License

Available under the CC0-1.0 license.
