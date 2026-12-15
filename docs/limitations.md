# Current Limitations

This document tracks known gaps, visual rough edges, and unverified areas on `main`.

## Missing World Elements

- **No dynamic geometry**: Entities (mobs, players, items), block entities (chests, signs, banners, beds), and particles are bypassed in vanilla and not yet added to the TLAS.
- **No atmosphere extras**: Clouds, rain/snow weather, distance fog, stars, moon disc, and custom Nether/End sky visuals are not rendered yet (dimensions without a sky fall back to flat fog color).
- **Single translucent layer**: Only the nearest translucent surface per pixel is blended over the opaque hit; stacked stained glass or glass seen through water drops behind the first translucent hit.

## Lighting & Shading

- **Raw direct sun only**: One hard sun shadow ray per pixel with no soft sun disc, no indirect diffuse GI, no ray-traced ambient occlusion, no reflections, and no refraction/water absorption.
- **No denoising or accumulation**: Not yet implemented (planned with NVIDIA NRD).
- **Dark back-lit foliage**: Grass, flowers, and cross-model plants shade purely from their geometric face normal, so faces turned away from the sun appear dark (no two-sided / subsurface transmittance yet).
- **Translucent shadows**: Translucent blocks do not cast shadows (no tinted stained-glass shadows) and use vanilla sky light instead of tracing their own sun shadow ray.
- **Underwater brightness**: Water currently blends its surface texture over the underwater terrain without depth-based absorption or underwater caustics/attenuation, making shallow sand/clay beds appear overly bright.

## Memory & Performance

- **No BLAS compaction**: Terrain BLASes are built uncompacted (~594 MB for ~5.5M triangles at render distance 12).
- **No performance tuning pass yet**: No shader profiling, dynamic budgets, or user-facing quality settings exist yet. (When benchmarking later, measure on real 3D worlds rather than superflat.)

## Edge Cases & Platform Limits

- **Hardware requirement**: Requires a Vulkan 1.2 GPU and driver supporting `VK_KHR_ray_query` and `VK_KHR_acceleration_structure`.
- **Untested scenarios**: The Nether, the End, rain/thunderstorms, and high-speed movement with view bobbing have not yet been thoroughly validated in-game.
- **Live window resize**: Growing the window at runtime triggers a pre-existing vanilla Vulkan swapchain validation error (`runClientGameTest` launches at the target size instead).
- **Sync validation blind spot**: Khronos synchronization validation cannot observe raw buffer-device-address reads inside `terrain.slang`, so terrain vertex buffer lifetime hazards require careful review of vanilla's mesh release timing.
- **CI workflow**: `.github/workflows/build.yml` builds inside the Nix shell for `slangc` and has not yet been verified on GitHub Actions.
