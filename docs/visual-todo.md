# Visual Roadmap & Porting TODO

Target visual bar: **Complementary Unbound (`SHADER_STYLE = 4`, High profile)** plus your personal overrides from `ComplementaryUnbound_r5.10.1.zip.txt`, adapted natively to Sunflower's hardware ray-traced pipeline.

## Your Custom Overrides Found

From `ComplementaryUnbound_r5.10.1.zip.txt`:

| Setting | Value | Status in Sunflower |
| --- | --- | --- |
| `ENTITY_SHADOW=2` | Full (entities + block entities) | **Done natively** (all entities, block entities, and player are in the TLAS) |
| `COLORED_LIGHTING=256` | ACT colored block lighting (8 chunks) | **Done natively** (`LightGrid` + ReSTIR DI + GI), with colored light fog, portal edge effect, and connected glass |
| `WORLD_SPACE_REFLECTIONS=1` | World-space reflections | **Done natively** (full-TLAS reflections on materials, water, and glass) |
| `T_SATURATION=1.20` | 1.20× color saturation | **Done** (default of the saturation setting) |
| `RAIN_PUDDLES=1` | Puddles in rain | **Done natively** (a ray decides where rain reaches the ground) |
| `LIGHTSHAFT_SMOKE=true` | Volumetric smoke in lightshafts | **Done natively** (animated smoke in ray-traced lightshafts) |
| `NIGHT_NEBULAE=1` | Procedural night sky nebulae | **Done** |
| `ANISOTROPIC_FILTER=4` | 4× anisotropic texture filtering | **Done natively** (ray differentials; default of the setting) |

---

## TODO List (Sorted by Visual Impact)

### Tier 1 — Transformative Visual Impact

- [x] **1. Physical Sky, Sun/Moon & Dimension Atmospheres**
  - Unbound's own sky, light, and ambient colors across sunrise, noon, sunset, dusk, and moonlit night, mixed in its gamma space.
  - Unbound round sun & moon discs (`-40°` tilted sun path, horizon visibility, visible through rain, moon-phase highlights).
  - Biome-aware **Nether** fog/ambient palette (Wastes, Crimson, Warped, Basalt Deltas, Soul Valley) and custom **End** purple sky + End stars.
- [x] **2. Volumetric Fog, Lightshafts & Colored Light Fog**
  - Atmospheric distance fog, chunk-border fog, and **cave fog** (including sulfur/ice cave tints).
  - Scene-aware **volumetric lightshafts (godrays)** with **volumetric smoke (`LIGHTSHAFT_SMOKE`)** tuned for noon, saturated sunset, night, rain, underwater, and Pale Garden.
  - **Colored light fog (`COLORED_LIGHT_FOG`)** around torches, lanterns, lava, and portals.
  - Dimension volumetrics: **Nether Storm** and **End Beams** / **End Flashes**.
- [x] **3. Realistic Water, Glass & Multi-Layer Translucency**
  - Multi-layer translucent ray tracing (stacked stained glass, glass through water, overlapping smoke).
  - Unbound animated multi-octave wave normals, shoreline **foam**, animated **underwater caustics**, biome-clamped watercolor + bright cave water, underwater fog & screen distortion.
  - Hardware RT Fresnel **water reflections**, **refraction**, and Beer-Lambert depth absorption.
  - **Fancy Glass** (Fresnel reflections, tinted stained-glass shadows & transmission, connected glass look).
- [x] **4. Integrated PBR+ Material System & Rain Puddles**
  - Per-block/entity/particle roughness, metallic Fresnel (gold, iron, copper, diamond, emerald, redstone, amethyst, ice, polished stone), and accurate per-texel emissive masks.
  - **Unbound Glowing Ores** (all ores: iron, gold, copper, redstone, lapis, emerald, diamond, nether quartz, nether gold, gilded blackstone, ancient debris, modded), **glowing amethyst**, and **glow lichen**.
  - **Rain Puddles (`RAIN_PUDDLES=1`)**: darkened wet surfaces and reflective puddles on outdoor surfaces during rain (using sky/rain ray visibility so they never appear under glass roofs).
- [x] **5. Post-Processing: Bloom, Tonemapping & Color Grading**
  - **Bloom fog** (moved here from #2, as it needs bloom's mips).
  - Multi-mip **Bloom** (`0.12` strength) + **Distant Light Bokeh** so emissives, ores, sun, and portals visibly glow.
  - Rest of the tonemapper (Unbound's curve with its `1.05` contrast and dark lift is already in): **`1.20` saturation (`T_SATURATION=1.20`)**, `0.25` dark/night desaturation, smooth white-path highlight rolloff, subtle **vignette**, and sharpening.

### Tier 2 — World Life & Atmosphere Polish

- [x] **6. Unbound Volumetric Clouds**
  - Realistic puffy volumetric clouds (altitude 192, indoor/closed-area check, rain cloud thickening, time-of-day lighting, reflected in water & glossy surfaces).
- [x] **7. Foliage Subsurface Transmittance & Waving World**
  - Two-sided subsurface scattering / translucency on leaves, grass, flowers, and crops (fixes dark back-lit foliage).
  - Waving grass/flowers/crops, leaves, and vines (suppressed indoors), and water. Lava stays still.
- [x] **8. Night Sky Specials & Weather Polish**
  - **Procedural Night Nebulae (`NIGHT_NEBULAE=1`)** (unique galaxy nebulae each night).
  - Twinkling **Night Stars**, **Unbound Aurora Borealis** (full moon in snowy biomes), and **Unbound Rainbows** after rain.
  - **Improved Rain & Special Biome Weather** (light & warmer rain streaks, desert/jungle/biome atmospheric weather).

### Tier 3 — Detail & Finishing Touches

- [x] **9. Special Portals & Entity Effect Parity**
  - Custom animated **Nether Portal** swirl + **portal edge glow (`PORTAL_EDGE_EFFECT`)** and custom **End Portal** parallax starfield.
  - Entity effect parity: enchantment glint, creeper/TNT white flash, full hurt-red flash, boat water mask, glowing/burning entity lights.
- [x] **10. Anisotropic Texture Filtering & Selection Outline**
  - **4× Anisotropic filtering (`ANISOTROPIC_FILTER=4`)** in `ray_traversal.slang` using ray-differential / elliptical footprints for crisp oblique terrain textures.
  - Optional styled block selection outline.

---

## Rendering optimizations

- [x] **ReSTIR GI, removed again**: Diffuse indirect light reused what the rays of the last 20 frames and of up to 3 neighbours had found, which made the raw light 5 times less grainy. Once NRD's RELAX came after it, the picture had the same grain with and without it, standing and walking, while it took 4.2–4.6 ms at 2560×1440 and let light that was gone linger 2–3 times as long.
- [x] **No switches for the radiance cache and for light changes**: Other effects stand on both, so they always run. The cache no longer needs `Indirect Light` either.
- [x] **Shadows inside water instead of on it**: The water's color takes the sun from the radiance cache, as an average along the camera's way through the water. The hard outlines on the surface are gone, at the same cost.
- [x] **No circle on water in fast flight**: Water cells of both sizes are filled near the distance where they change, and count from their first frame on, so the hard shadow on the surface no longer shows around the camera.
- [x] **Faster spatial pass for ReSTIR DI**: `restir_di_spatial` takes 2.6–3.0 instead of 9.4–9.9 ms at 2560×1440 where lamps light everything, as bright and as noisy as before. It weighs each neighbour against the pixel alone instead of all five surfaces against each other, which needs no scratch memory.
- [x] **Grass on the sides of grass blocks**: It lies on top of the dirt on all of them, where rays used to meet either of the two.
- [x] **World-Space Voxel Radiance Cache**: A hash table of the light on every block side around the camera, where diffuse and reflected rays end instead of falling back to vanilla's light levels, for any number of bounces. At 1920×1080 over the forest, `gi_diffuse` takes 2.32 instead of 3.35 ms by day and 2.17 instead of 3.12 ms at night. Keeping the cache up to date takes 0.60 and 0.57 ms of that back, so the whole frame gets 0.4 and 0.6 ms faster, for 26 MB.
- [x] **Temporal 3D Grid for Volumetrics**: `air_light_pass.slang` finds the light of the sun and of emissive blocks in 8×8 pixel columns of 64 slices, averaged over time where it is in the world. `volumetric_pass.slang` adds it up for lightshafts, colored light fog, and End beams without rays of its own. The Nether's storm needs no light, so it is marched as before.
- [x] **Temporal / Checkerboard Clouds**: `camera_clouds_pass.slang` takes one march for every fourth pixel per frame and averages 16 of them over time, moved along with camera and wind, instead of up to 8 marches for every pixel in `composite_pass.slang`. At 1920×1080, the clouds take 0.21 instead of 0.61 ms with half of the picture full of them, and 0.12 instead of 0.27 ms over the forest, with less grain and edges as sharp as before, for 27.5 MB more at 1280×720.
- [x] **Split `gi_diffuse` / `gi_specular` + lightweight `candidateAlpha`**: Diffuse and specular GI are separate passes, and cutout tests only decode UVs and the vertex alpha. Both together take 3.66 instead of 4.26 ms at 1920×1080, all of it from the higher wave occupancy of `gi_diffuse`. The lighter cutout test made no measurable difference, and neither would a separate material for bounces, as the driver already drops what they don't use.
- [x] **Hands and held lights** use an opaque shader when possible, skip empty columns between hands and build only sampled bloom levels.
- [x] **Optional render targets** follow the active anti-aliasing, debug and warp modes. Turning off tracing releases frame images and reservoirs.
- [x] **Temporal reuse** follows one camera and lighting history decision. Sun shafts and lamp glow react faster when nearby air cells agree on a change.
- [x] **Terrain instances** keep stable positions across local edits. Camera movement updates translations, and moving foliage and dynamic geometry still refresh every frame.

## Denoising, upscaling and frame generation

- [x] **NVIDIA NRD denoising of diffuse light and reflections** with RELAX, which is made for ReSTIR. Takes 3.0 ms at 1920×1080.
- [x] **Soft sun shadows** with NRD's SIGMA: rays to all of the sun's disc instead of its center. Takes 0.9 ms at 1920×1080.
- [x] **Anti-aliasing** with TAA and FXAA, and an average over time for the volumetrics.
- [x] **FSR 4 and FSR 3.1** upscaling and frame generation are experimental and off by default. Frame generation has an optional refresh-rate limit and F3 pacing diagnostics.
- [x] **DLSS** upscaling and generation are integrated and packaged for Linux and Windows.
- [ ] **Hardware testing** remains open for DLSS on NVIDIA, both vendor paths on Windows, and frame pacing on variable-refresh displays. See [current limitations](limitations.md).
- [ ] **XeSS** remains deferred.
