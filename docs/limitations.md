# Current Limitations

This document tracks known gaps, visual rough edges, and unverified areas on `main`.

## Missing World Elements

- **Simplified entity effects**: The enchantment glint, the white flash of creepers and TNT, the end portal's starfield (a flat dark teal instead), and the dissolving ender dragon are not reproduced. Hurt mobs are tinted red by multiplication, which is weaker than vanilla on dark skins. Water shows inside boats, because vanilla's depth-only water mask has no counterpart.
- **Off-screen block entities**: Vanilla only extracts block entities from visible sections, so a chest or banner behind the camera casts no shadow into view.
- **Modded moving blocks**: Pistons and falling blocks are meshed through vanilla's block renderer, so models that only exist through Fabric's renderer API fall back to their vanilla parts. Other mods' custom feature renderers still draw with vanilla, on top of the traced image.
- **Text on top**: Sign text and name tags are drawn by vanilla with its own light levels, so they neither receive traced shadows nor appear behind traced glass as if tinted by it.
- **No atmosphere extras**: Clouds, rain and snow, and the Overworld's stars are not rendered yet. End flashes only brighten the End's beams; their own disc is missing.
- **Flat air**: The sky doesn't change with the camera's height.
- **Modded dimensions**: Those without a skybox count as the Nether, whatever they look like. Night vision, the void's darkness, and the fog of the wither and the dragon fight have no effect.
- **Single translucent layer**: Only the nearest translucent surface per pixel is blended over the opaque hit; stacked stained glass or glass seen through water drops behind the first translucent hit. The same goes for overlapping smoke puffs.

## Fog & Volumetrics

- **Grain**: The volumetrics use random samples without a denoiser. Blending 6×6 half-resolution texels hides most of the grain, but some remains around groups of lights and in the Nether.
- **Reflections and indirect light have no fog**: Surfaces reflect distant terrain without haze, and lightshafts, storm, and beams don't show in reflections.
- **One medium per view**: Fog depends on what the camera is in. Looking into water from above, the water itself has no fog, and air behind a water surface seen from below has none either.
- **Volumetrics know one depth per pixel**: They are marched for every other pixel of every other row, so thin things like distant grass may take the volumetrics of the nearest depth nearby.
- **Caves are judged at the camera**: As in Complementary, cave fog depends on the camera's sky light and its depth below Y = 61.9. A cave inside a mountain above that has none, and neither has a tunnel seen from outside.
- **Scene-aware lightshafts read the heightmap**: Complementary looks into its shadow map to find out whether the camera stands under a canopy. Here the world's heightmap says so, which doesn't know glass from stone and gives water no extra weight. After a teleport the shafts are at their new strength at once.
- **Colored light fog is an approximation**: Complementary floods a grid with light. Here each emitter has the glow that this would settle at in open air. Glow doesn't creep around corners, large lakes of lava may glow up to 1.4 times as much, and a held light has no glow, as in Complementary.
- **Water in lightshafts is recognized by its tint**: Any translucent block with a tint counts as water there, so modded tinted glass would too.
- **Noise jumps**: Smoke, storm, and beams jump once an hour. World positions repeat every 64,000 blocks, starting at 32,000, where only the End's beams show a seam.

## Lighting & Shading

- **Light is split up differently**: Complementary adds sun and ambient light before it decodes both. Ray-traced shadows need them apart, so the sun counts for what it adds to that sum. Where light bounces more than in Complementary, the result differs on purpose.
- **One traced bounce**: Further bounces use vanilla's sky light level at the hit, and nothing but a faint floor (`minLight`, from the brightness setting) in places without any. Caves are therefore darker away from lights than with more bounces, and light from outside doesn't reach around several corners.
- **No real materials**: All surfaces share one roughness and are dielectric: no metals, no wet or polished blocks, no LabPBR. At a low roughness grass and leaves shine as much as stone.
- **Which texels glow is a guess**: Bright texels of a light-emitting block glow, dark ones don't, which also lights up pale parts that shouldn't, such as a campfire's stones.
- **Translucent surfaces are left out of traced light**: Water and glass reflect nothing and take vanilla's light levels instead of emissive blocks' light. Reflections and indirect light don't see them either, and neither kind of light is tinted by stained glass.
- **Lights dim at shadow edges for a moment**: ReSTIR's reuse assumes that neighbours and the previous frame see the same lights. The final shadow ray prevents leaks, but near the edges of shadows with several lights the result can be a little too dark, and a moving shadow may trail by up to 20 frames.
- **Vanilla light beyond the grid**: Emissive blocks farther than 128 blocks away, or 64 up or down, light their surroundings through vanilla's block light levels, with a fade over the last 16 blocks, and don't glow.
- **Lights other than blocks**: Burning or glowing entities, dropped items, what other players hold, fireworks, and explosions give no light. A held light reaches the world, but vanilla draws the hand itself with its own light level.
- **Emissive blocks need a mesh**: A section's lights appear once vanilla has meshed it, so those behind the camera may come in later than the ones in view while a world loads.
- **No denoiser yet (raw 1-spp noise)**: Indirect diffuse light, rough reflections, and ReSTIR DI run at 1 ray per pixel without a denoiser, so they are visibly noisy. Sun shadows stay sharp (`RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH`) with no sun-disc jitter. Denoising (NVIDIA NRD), upscaling, frame generation, and performance tuning are intentionally deferred until the core visuals are in place.
- **Dark back-lit foliage**: Grass, flowers, and cross-model plants shade purely from their geometric face normal, so faces turned away from the sun appear dark (no two-sided / subsurface transmittance yet).
- **Shadows on foliage ignore the wind**: Plants and leaves in the shadow of a waving tree are shaded as if it stood still, while its shadow on the ground around them sways by up to a texel.
- **Translucent shadows**: Translucent blocks do not cast shadows (no tinted stained-glass shadows) and use vanilla sky light instead of tracing their own sun shadow ray.
- **Underwater brightness**: Water currently blends its surface texture over the underwater terrain without depth-based absorption or underwater caustics/attenuation, making shallow sand/clay beds appear overly bright. Only a camera under water sees underwater fog and beams.

- **Translucent and glowing entities**: Slimes' outer layer, smoke, flames, and beacon beams cast no shadows. Particles are lit as if facing up, whichever way they are seen.

## Memory & Performance

- **Dynamic geometry is rebuilt every frame**: Its CPU capture, upload, and BLAS builds scale with the number of visible triangles and have not been measured in crowded scenes such as mob farms. Past 512 distinct textures in a frame, further ones render white.
- **Screen-sized memory**: At 1280×720, the images take about 87 MB (3.7 MB of it for the volumetrics and the light fog) and the reservoirs 35 MB; at 1920×1080 it is about 2.25 times as much (~270 MB). All of it stays allocated with the features turned off, the debug image included.
- **GPU cost (unoptimized)**: At 1280×720 the volumetric pass takes 0.3 ms over a forest and up to 2.6 ms in the most expensive scenes of the game test (RX 9060 XT, measured with validation on). It hasn't been measured at 1920×1080 since it was rewritten. ReSTIR DI and indirect diffuse/specular tracing run at full native resolution with 1 diffuse + 1 specular bounce and secondary shadow rays, and have not yet been optimized (deferred until visuals are complete). Reflection rays cost as much at the default roughness, where they barely show, as at a low one.
- **CPU cost of the TLAS**: Writing every section's instance and records takes 0.4–1.1 ms per frame at 12 chunks, by far the largest part of recording a frame. All passes together take under 0.1 ms.
- **Light grid in lava lands**: A grid over large lava lakes may take several MB, built anew and uploaded whenever the camera has moved 8 blocks. This hasn't been measured in the Nether.
- **No quality presets**: Every ray count is fixed.

## Edge Cases & Platform Limits

- **Hardware requirement**: Requires a Vulkan 1.2 GPU and driver supporting `VK_KHR_ray_query` and `VK_KHR_acceleration_structure`.
- **Motion vector gaps**: Particles count as standing still in the world. Translucent surfaces have none of their own: a pixel has the motion of what lies behind the water or glass. Animated textures (water, fire) and moving shadows don't show up in them either.
- **Reprojection view shows texel edges**: It samples the previous frame bilinearly while block textures are sampled with nearest filtering, so thin lines along texel edges are expected under motion. Wide bands or whole surfaces lighting up are not.
- **Untested scenarios**: Portal travel in survival, modded dimensions and biomes, and high-speed movement with view bobbing have not yet been thoroughly validated in-game.
- **Live window resize**: Growing the window at runtime triggers a pre-existing vanilla Vulkan swapchain validation error (`runClientGameTest` launches at the target size instead).
- **Reading validation output**: The layer reports "WRITE_AFTER_READ hazard detected" and the like, without `SYNC-HAZARD` and often without `VUID`. Look for `/ERROR]` lines in the log instead.
- **Sync validation blind spot**: Khronos synchronization validation cannot observe raw buffer-device-address reads inside `terrain.slang`, so vertex buffer lifetime hazards require careful review of vanilla's mesh release timing.
- **CI workflow**: `.github/workflows/build.yml` builds inside the Nix shell for `slangc` and has not yet been verified on GitHub Actions.
