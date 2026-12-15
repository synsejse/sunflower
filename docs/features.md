# Implemented Features

This document tracks what Sunflower currently renders and supports on `main`.

## Vulkan & Ray Tracing Foundation

- **Forced Vulkan backend**: Bypasses vanilla's OpenGL-first backend selection and boots directly on Minecraft 26.3's native Vulkan backend (`RenderPearl`).
- **Hardware ray tracing requirement**: Requests `VK_KHR_acceleration_structure`, `VK_KHR_ray_query`, `VK_KHR_deferred_host_operations`, buffer device address, descriptor indexing, and scalar block layout through vanilla's device feature selection. GPUs without ray query fail cleanly at startup via vanilla's unsupported-backend dialog.
- **Shared device & allocator**: Runs on vanilla's `VulkanDevice`, graphics/command submission path, and VMA allocator (with `VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT` enabled).
- **Zero-copy terrain buffers**: Adds storage, buffer device address, and acceleration-structure read-only usage bits to vanilla's vertex buffers so BLAS builds and shaders read vanilla's terrain heaps directly.
- **Slang shader pipeline**: Compiles `.slang` entry points in `src/client/shaders/` to SPIR-V 1.5 with `slangc` via Gradle (`./gradlew compileShaders`) and bundles them as client resources.

## Scene & Acceleration Structures

- **Per-section terrain BLASes with async compaction**: Builds bottom-level acceleration structures from vanilla's uploaded `CompiledSectionMesh` buffers (opaque BLAS for `SOLID` + `CUTOUT`, separate translucent BLAS for `TRANSLUCENT`), sharing one dynamically grown `QuadIndexBuffer`, then asynchronously queries compacted sizes (`VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR`) and copies ready BLASes into right-sized storage without stalling the CPU.
- **Budgeted BLAS builds**: Replaces modified sections immediately and throttles brand-new section builds (64 per frame, nearest first) to avoid world-load hitches.
- **Camera-relative TLAS**: Rebuilds the top-level acceleration structure and 48-byte `GeometryRecord` table each frame relative to the camera position to preserve floating-point precision far from the world origin.
- **Off-screen section compilation**: Schedules dirty sections outside the camera frustum (up to 16 chunks, nearest columns first, budgeted per frame) so behind-camera terrain still casts shadows into view.
- **Pure albedo & tint meshing**: Disables vanilla ambient occlusion and directional cardinal shading while ray tracing is active so terrain vertex colors carry pure biome/block tint.

- **Dynamic scene**: Captures what vanilla submits for entities, block entities, moving blocks (pistons, falling sand), block displays, held and dropped items, armor, leashes, flames, beacon beams, and particles, and rebuilds up to three BLASes from it every frame (opaque, translucent, shadow-only).
- **Unseen shadow casters**: The first-person player and entities within 48 blocks that vanilla culls go into a shadow-only BLAS, which shadow rays hit and camera rays don't.
- **Bindless textures**: Up to 512 textures per frame (slot 0 = block atlas, slot 1 = white), so entity skins, item atlases, and particle sheets are sampled by index in one shader.
- **Previous vertex positions**: Every dynamic vertex carries its position in last frame's camera space, matched per entity or block entity, from which the G-buffer pass computes motion vectors (`loadPrevPosition` in `terrain.slang`).

## Ray-Traced Rendering

- **Multi-pass compute pipeline**: A G-buffer pass, passes for sun shadows, emissive blocks (ReSTIR DI), and indirect light + reflections, and a composite pass, with normals + roughness, linear `viewZ`, and 2.5D motion vectors kept ready for later denoising and upscaling.
- **Primary ray tracing**: Traces primary camera rays (`gbuffer.slang`) using a single `RayQuery`, replacing vanilla's sky, terrain, entity, block entity, and particle draws (clouds and weather are skipped).
- **Live block atlas & mipmapping**: Samples vanilla's live block texture atlas with ray-footprint mip level selection and biome tint.
- **Alpha-tested cutouts**: Evaluates atlas alpha (`>= 0.5`) on non-opaque `CUTOUT` geometry for both primary rays and shadow rays (leaves, grass, flowers, vines); entities and items use vanilla's `0.1` threshold.
- **Single-layer translucency**: Captures the nearest translucent hit (`alpha >= 0.1`) along the primary ray and blends it over the opaque background with hue-preserving transmission (water, stained glass, smoke). Additive surfaces such as glowing eyes add to the background instead.
- **Sharp ray-traced sun and moon shadows**: Traces one alpha-tested shadow ray per front-facing hit toward whichever of sun and moon is up, or the End's light (`sun_shadow.slang`). Their path leans 40° to the south, so shadows fall diagonally even at noon.
- **Emissive blocks as real lights**: Every light-emitting block within 128 blocks (64 vertically) lights its surroundings in its own color and casts shadows: amber torches and lanterns, cyan soul fire, green copper torches, orange lava, red redstone, violet portals and amethyst, and so on, with a tint from the block's map color for the rest, including modded ones. Light blocks count too. The bright texels of such blocks glow. A light-emitting block in either hand lights the way as well.
- **ReSTIR DI**: Each pixel picks one light out of all in range with two shadow rays in total, reusing the picks of the last 20 frames and of up to 4 neighbours, so the cost hardly depends on how many lights there are.
- **Indirect light**: One cosine-distributed ray per pixel finds light from other surfaces and the sky. What it hits is lit by the sun or an emissive block through another shadow ray, and by vanilla's light levels for all further bounces.
- **Reflections**: One GGX-distributed ray per pixel finds what a surface reflects, at one roughness for all surfaces (0.85 by default, 0.05–1.0). The sun's own highlight is computed directly and takes on the sun's shadow.
- **Fallbacks to vanilla's light levels**: Emissive blocks, indirect light, and reflections can each be turned off. Vanilla's block light or sky light then stands in, as it does beyond the reach of the light grid.
- **Physical Overworld sky**: Rayleigh, Mie, and ozone scattering in closed form, from a cobalt noon over a golden and crimson sunset and a violet dusk to a deep blue, moonlit night. The biome's own sky color tints it gently, e.g. gray in the Pale Garden. Rain and thunder cover it with overcast clouds, through which the discs still shimmer.
- **Sun and moon**: A limb-darkened sun with a corona that reddens towards the horizon, and a moon lit as a sphere, with craters, maria, earthshine, and all eight phases. Sun and moon hand over smoothly at the horizon. Moonlight is cool blue, casts real shadows, and follows the phase (100 % when full, 35 % when new).
- **Directional sky light**: Indirect light and reflections see the same sky as the camera, so that a wall facing the sunset turns orange and the one behind it stays blue. Smooth surfaces reflect the discs and stars themselves.
- **Nether atmosphere**: A haze in a color of its own for Nether Wastes, Crimson Forest, Warped Forest, Basalt Deltas, and Soul Sand Valley, or vanilla's fog color for any other biome, blended over about 1.5 seconds. It is smoky above and ember-lit below, and lights caves softly in between lava and glowstone.
- **End atmosphere**: A violet void with an amethyst horizon, twinkling stars all around, and a violet light from a fixed direction that casts shadows.
- **Lightshafts**: Half-resolution rays of sun and moon with a traced shadow ray at each of 16 steps, up to 192 blocks away: golden at sunrise and sunset, faint at noon, silver-blue at night, and denser in rain and in misty biomes like the Pale Garden. Smoke curls through them, anchored to the world and drifting in the wind. Under water they become beams that the waves bundle.
- **Colored light fog**: The air glows around torches, lanterns, lava, and every other block in the light grid, and around a held light, in the light's own color. Two shadow rays per grid cell keep it from showing through walls.
- **Nether storm**: Drifting, wind-torn ash in the color of the biome's haze between Y = 28 and 228, lit from below near the lava seas. It hides what is behind it.
- **End beams**: Tall curtains of violet light with fiery spots around Y = 68 that sway in the void, behind islands and pillars. They brighten towards an End flash.
- **Distance, border and cave fog**: Haze that is thickest up to Y = 63 and takes on the color of the sky behind it, more of it at a low sun, at night, and in rain. Terrain fades into the sky before the last loaded chunks, and within 256 blocks in the Nether. Underground, distant walls fade to dark slate, or to a tint of their own in lush, dripstone, sulfur, icy, and deep dark caves.
- **Fog inside water, lava and powder snow**: Water takes the biome's color, darker in the deep. Blindness and the Warden's darkness close in as in vanilla.
- **Tonemapping**: A filmic curve, with dithering against banding in sky and fog.
- **Vanilla overlay integration**: Copies traced RGBA8 color and writes reverse-Z depth (`DepthWriter`) into vanilla's main render target so block outlines, block-breaking overlays, sign text, name tags, glowing outlines, debug gizmos, first-person hand/items, and HUD render and occlude cleanly on top.

- **Camera and object motion vectors**: Per-pixel motion for terrain, sky, and dynamic geometry down to single limbs, including view bobbing. History resets on world and dimension changes, `F7`, and resizes.
- **Debug views**: Albedo, normals, view depth, motion vectors, reprojection error, sun shadow, emissive light (ReSTIR DI), diffuse light, reflected light, and volumetrics instead of the finished frame, switched live in the settings under **Debug**.

## Controls & Configuration

- **Settings UI (YetAnotherConfigLib)**: Accessible from the top of vanilla's **Video Settings** screen and via **Mod Menu** (optional). Persists settings to `config/sunflower.json5` with instant live updates for lighting, exposure, sun shadow toggle, indirect light, reflections, emissive lights, surface roughness, fog, volumetric light and its intensity, lightshaft smoke, colored light fog, off-screen shadow radius, per-frame BLAS build budget, and debug view.
- **`F7`**: Toggles between Sunflower ray tracing and vanilla's renderer (persisted in `sunflower.json5`, remeshes sections to switch vertex shading).
- **`F10`**: Hot-reloads compiled SPIR-V shaders from `build/generated/shaders` after running `./gradlew compileShaders`, keeping the previous pipelines if reloading fails.
- **F3 GPU memory & buffer telemetry**: Appends live VRAM usage/budget (via `VK_EXT_memory_budget` + VMA heap budgets), Sunflower total GPU memory, triangle/BLAS counts, compaction progress and memory saved, and per-buffer sizes (`BLAS`, `Dynamic`, `TLAS`, `Scratch`, `Idx`, `Lights` for the number of emissive blocks and their buffers, `Rsv` for ReSTIR's reservoirs, and `RT` for the screen-sized images and uniforms) directly under the GPU driver line in vanilla's F3 debug screen.
- **Validation & muted runs**: Gradle switches `-Psunflower.validation` (core + sync validation layers), `-Psunflower.mute` (`ALSOFT_DRIVERS=null`), and `-Psunflower.world=<save>`.
- **GPU profiling**: `-Psunflower.profile` logs the GPU time of each pass, averaged over 120 frames. `-Psunflower.benchmark` makes the game test only measure the forest at 1920×1080, with everything on and then without each part (not together with validation).
- **Automated client gametest**: `./gradlew runClientGameTest` (plus `scripts/headless.sh`) runs a headless, muted client test covering forest/river, outline/hand occlusion, block entities, mobs, items, the player's shadow, one of each other kind of dynamic geometry, block cracks, day-to-night lighting, the sky from sunrise to midnight, the moon's phases, rain and thunder, lightshafts from sunrise to night, rain fog, deep water, a long lit cave, darkness and powder snow, the Nether's storm, the End's beams and a flash, the End, five Nether biomes, the way back to the Overworld, `F7` toggle, `F10` reload, settings screens, live shadow toggle, alternate resolution, world switching, a dark hall with a dozen kinds of light under every light setting, broken and held lights, a camp at night and in the morning, and all debug views with the camera, a mob, and an item in motion, saving screenshots to `build/sunflower-m1/`.
