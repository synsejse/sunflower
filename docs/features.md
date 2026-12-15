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
- **Overworld sky**: Complementary Unbound's gradients and formulas for noon, sunset, and night, built on the biome's own sky color, with its glare around the sun and the moon. Rain mutes them, differently in snowy and dry biomes.
- **Sun and moon**: Unbound's round discs on a path tilted by 40°, also visible through rain. The moon has a drifting pattern of spots, crescents, and a ring when new. Sun and moon hand over smoothly at the horizon. As in Complementary, the moon's phase changes the strength of highlights, not of its light.
- **Directional sky light**: Indirect light and reflections use the same colors as the visible sky. Half of the sky's light is Complementary's even ambient color, and half depends on the direction, so that a wall facing the sunset is warmer than the one behind it. Smooth surfaces reflect the discs and stars themselves.
- **Nether atmosphere**: Complementary's colors for Nether Wastes, Crimson Forest, Warped Forest, Basalt Deltas, and Soul Sand Valley, or one made from vanilla's fog color for any other biome, blended gradually. Lava adds light from below.
- **End atmosphere**: A dark violet sky with stars, and a violet light from straight above that casts shadows. End flashes light the island in orange and violet.
- **Lightshafts**: Half-resolution rays of sun and moon in Complementary's colors and strengths for each time of day, rain, sandstorms, and the Pale Garden, with a traced shadow ray at each step instead of a shadow map. They take on the tint of stained glass and water on the light's way. They are scene-aware: under a canopy or a roof with gaps they grow stronger over a few seconds. Smoke (`LIGHTSHAFT_SMOKE`) drifts through them, and under water the waves bundle them into beams.
- **Colored light fog**: The air glows around every block in the light grid, in Complementary's color for that block. Shadow rays keep the glow from showing through walls. Daylight outshines it.
- **Nether storm**: Complementary's drifting storm in the color of the biome, thickest at Y = 28 and reaching up to Y = 228. It hides what is behind it.
- **End beams**: Complementary's curtains of light around Y = 68 that sway in the void, violet with fiery spots, and pinker and more orange while the dragon fights. The island and its pillars cast shadows into them. An End flash sets the beams below it on fire.
- **Distance, border and cave fog**: Haze that is thickest up to Y = 63 and takes on the colors of the sky, with snowstorms and sandstorms in it. Terrain fades into the sky before the last loaded chunks, and within 256 blocks in the Nether. Underground, distant walls fade to dark gray, or to yellow-green in Sulfur Caves.
- **Fog inside water, lava and powder snow**: Water takes the biome's color. Blindness and the Warden's darkness close in regardless of the settings.
- **Tonemapping**: Complementary's curve (Lottes) with its contrast and its lift of dark colors, with dithering against banding in sky and fog. Its saturation and highlight settings are still to come.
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
- **Partial game tests**: `-Psunflower.scenes=skies,volumes` renders only some of `landscape`, `skies`, `volumes`, `nether`, `end`, `yard`, `motion`, and `lights`. `skies` and `volumes` include the Nether and the End, which are visited once for both. Without the property, everything runs.
- **Automated client gametest**: `./gradlew runClientGameTest` (plus `scripts/headless.sh`) runs a headless, muted client test covering forest/river, outline/hand occlusion, block entities, mobs, items, the player's shadow, one of each other kind of dynamic geometry, block cracks, day-to-night lighting, the sky from sunrise to midnight, the moon's phases, rain and thunder, lightshafts from sunrise to night, rain fog, deep water, a long lit cave, darkness and powder snow, the Nether's storm, the End's beams and a flash, the End, five Nether biomes, the way back to the Overworld, `F7` toggle, `F10` reload, settings screens, live shadow toggle, alternate resolution, world switching, a dark hall with a dozen kinds of light under every light setting, broken and held lights, a camp at night and in the morning, and all debug views with the camera, a mob, and an item in motion, saving screenshots to `build/sunflower-m1/`.
