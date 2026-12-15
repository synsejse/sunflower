# Current Limitations

This document tracks known gaps, visual rough edges, and unverified areas on `main`.

## Missing World Elements

- **Simplified entity effects**: The enchantment glint, the white flash of creepers and TNT, the end portal's starfield (a flat dark teal instead), and the dissolving ender dragon are not reproduced. Hurt mobs are tinted red by multiplication, which is weaker than vanilla on dark skins. Water shows inside boats, because vanilla's depth-only water mask has no counterpart.
- **Off-screen block entities**: Vanilla only extracts block entities from visible sections, so a chest or banner behind the camera casts no shadow into view.
- **Modded moving blocks**: Pistons and falling blocks are meshed through vanilla's block renderer, so models that only exist through Fabric's renderer API fall back to their vanilla parts. Other mods' custom feature renderers still draw with vanilla, on top of the traced image.
- **Text on top**: Sign text and name tags are drawn by vanilla with its own light levels, so they neither receive traced shadows nor appear behind traced glass as if tinted by it.
- **No atmosphere extras**: Clouds, rain/snow weather, distance fog, stars, moon disc, and custom Nether/End sky visuals are not rendered yet (dimensions without a sky fall back to flat fog color).
- **Single translucent layer**: Only the nearest translucent surface per pixel is blended over the opaque hit; stacked stained glass or glass seen through water drops behind the first translucent hit. The same goes for overlapping smoke puffs.

## Lighting & Shading

- **Raw direct sun only**: One hard sun shadow ray per pixel with no soft sun disc, no indirect diffuse GI, no ray-traced ambient occlusion, no reflections, and no refraction/water absorption.
- **No denoising or accumulation**: Not yet implemented (planned with NVIDIA NRD). Its shadow denoiser, SIGMA, takes a penumbra size computed from the distance to the occluder. `SUN_SHADOW` only holds visibility, and its ray stops at the first occluder it finds rather than the nearest.
- **Dark back-lit foliage**: Grass, flowers, and cross-model plants shade purely from their geometric face normal, so faces turned away from the sun appear dark (no two-sided / subsurface transmittance yet).
- **Translucent shadows**: Translucent blocks do not cast shadows (no tinted stained-glass shadows) and use vanilla sky light instead of tracing their own sun shadow ray.
- **Underwater brightness**: Water currently blends its surface texture over the underwater terrain without depth-based absorption or underwater caustics/attenuation, making shallow sand/clay beds appear overly bright.

- **Translucent and glowing entities**: Slimes' outer layer, smoke, flames, and beacon beams cast no shadows. Particles are lit as if facing up, whichever way they are seen.

## Memory & Performance

- **Dynamic geometry is rebuilt every frame**: Its CPU capture, upload, and BLAS builds scale with the number of visible triangles and have not been measured in crowded scenes such as mob farms. Past 512 distinct textures in a frame, further ones render white.
- **G-buffer memory**: The screen-sized images take about 57 bytes per pixel (roughly 53 MB at 1280×720, 120 MB at 1920×1080, 470 MB at 3840×2160), the debug image included even while no debug view is on.
- **No performance tuning pass yet**: No shader profiling or quality presets exist yet. (When benchmarking later, measure on real 3D worlds rather than superflat.)

## Edge Cases & Platform Limits

- **Hardware requirement**: Requires a Vulkan 1.2 GPU and driver supporting `VK_KHR_ray_query` and `VK_KHR_acceleration_structure`.
- **Motion vector gaps**: Only the reprojection debug view consumes them yet. Particles count as standing still in the world. Translucent surfaces have none of their own: a pixel has the motion of what lies behind the water or glass. Animated textures (water, fire) and moving shadows don't show up in them either.
- **Reprojection view shows texel edges**: It samples the previous frame bilinearly while block textures are sampled with nearest filtering, so thin lines along texel edges are expected under motion. Wide bands or whole surfaces lighting up are not.
- **Untested scenarios**: The Nether, the End, rain/thunderstorms, and high-speed movement with view bobbing have not yet been thoroughly validated in-game.
- **Live window resize**: Growing the window at runtime triggers a pre-existing vanilla Vulkan swapchain validation error (`runClientGameTest` launches at the target size instead).
- **Sync validation blind spot**: Khronos synchronization validation cannot observe raw buffer-device-address reads inside `terrain.slang`, so vertex buffer lifetime hazards require careful review of vanilla's mesh release timing.
- **CI workflow**: `.github/workflows/build.yml` builds inside the Nix shell for `slangc` and has not yet been verified on GitHub Actions.
