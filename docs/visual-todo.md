# Visual Roadmap & Porting TODO

Target visual bar: **Complementary Unbound (`SHADER_STYLE = 4`, High profile)** plus your personal overrides from `ComplementaryUnbound_r5.10.1.zip.txt`, adapted natively to Sunflower's hardware ray-traced pipeline.

## Your Custom Overrides Found

From `ComplementaryUnbound_r5.10.1.zip.txt`:

| Setting | Value | Status in Sunflower |
| --- | --- | --- |
| `ENTITY_SHADOW=2` | Full (entities + block entities) | **Done natively** (all entities, block entities, and player are in the TLAS) |
| `COLORED_LIGHTING=256` | ACT colored block lighting (8 chunks) | **Core done natively** (`LightGrid` + ReSTIR DI + GI); **Colored Light Fog** done too; still need its extras: **Portal Edge Effect**, **Connected Glass** |
| `WORLD_SPACE_REFLECTIONS=1` | World-space reflections | **Core done natively** (full-TLAS RT reflections; needs materials & water to shine) |
| `T_SATURATION=1.20` | 1.20× color saturation | **TODO** (Tier 1 — Tonemapping & Color Grading) |
| `RAIN_PUDDLES=1` | Puddles in rain | **TODO** (Tier 1 — Materials & Wetness) |
| `LIGHTSHAFT_SMOKE=true` | Volumetric smoke in lightshafts | **Done natively** (animated smoke in ray-traced lightshafts) |
| `NIGHT_NEBULAE=1` | Procedural night sky nebulae | **TODO** (Tier 2 — Night Sky Specials) |
| `ANISOTROPIC_FILTER=4` | 4× anisotropic texture filtering | **TODO** (Tier 3 — Texture Filtering) |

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
- [ ] **3. Realistic Water, Glass & Multi-Layer Translucency**
  - Multi-layer translucent ray tracing (stacked stained glass, glass through water, overlapping smoke).
  - Unbound animated multi-octave wave normals, shoreline **foam**, animated **underwater caustics**, biome-clamped watercolor + bright cave water, underwater fog & screen distortion.
  - Hardware RT Fresnel **water reflections**, **refraction**, and Beer-Lambert depth absorption.
  - **Fancy Glass** (Fresnel reflections, tinted stained-glass shadows & transmission, connected glass look).
- [ ] **4. Integrated PBR+ Material System & Rain Puddles**
  - Per-block/entity/particle roughness, metallic Fresnel (gold, iron, copper, diamond, emerald, redstone, amethyst, ice, polished stone), and accurate per-texel emissive masks.
  - **Unbound Glowing Ores** (all ores: iron, gold, copper, redstone, lapis, emerald, diamond, nether quartz, nether gold, gilded blackstone, ancient debris, modded), **glowing amethyst**, and **glow lichen**.
  - **Rain Puddles (`RAIN_PUDDLES=1`)**: darkened wet surfaces and reflective puddles on outdoor surfaces during rain (using sky/rain ray visibility so they never appear under glass roofs).
- [ ] **5. Post-Processing: Bloom, Tonemapping & Color Grading**
  - **Bloom fog** (moved here from #2, as it needs bloom's mips).
  - Multi-mip **Bloom** (`0.12` strength) + **Distant Light Bokeh** so emissives, ores, sun, and portals visibly glow.
  - Rest of the tonemapper (Unbound's curve with its `1.05` contrast and dark lift is already in): **`1.20` saturation (`T_SATURATION=1.20`)**, `0.25` dark/night desaturation, smooth white-path highlight rolloff, subtle **vignette**, and sharpening.

### Tier 2 — World Life & Atmosphere Polish

- [ ] **6. Unbound Volumetric Clouds**
  - Realistic puffy volumetric clouds (altitude 192, indoor/closed-area check, rain cloud thickening, time-of-day lighting, reflected in water & glossy surfaces).
- [ ] **7. Foliage Subsurface Transmittance & Waving World**
  - Two-sided subsurface scattering / translucency on leaves, grass, flowers, and crops (fixes dark back-lit foliage).
  - Waving grass/flowers/crops, leaves, water surface, lava, and rain (suppressed indoors).
- [ ] **8. Night Sky Specials & Weather Polish**
  - **Procedural Night Nebulae (`NIGHT_NEBULAE=1`)** (unique galaxy nebulae each night).
  - Twinkling **Night Stars**, **Unbound Aurora Borealis** (full moon in snowy biomes), and **Unbound Rainbows** after rain.
  - **Improved Rain & Special Biome Weather** (light & warmer rain streaks, desert/jungle/biome atmospheric weather).

### Tier 3 — Detail & Finishing Touches

- [ ] **9. Special Portals & Entity Effect Parity**
  - Custom animated **Nether Portal** swirl + **portal edge glow (`PORTAL_EDGE_EFFECT`)** and custom **End Portal** parallax starfield.
  - Entity effect parity: enchantment glint, creeper/TNT white flash, full hurt-red flash, boat water mask, glowing/burning entity lights.
- [ ] **10. Anisotropic Texture Filtering & Selection Outline**
  - **4× Anisotropic filtering (`ANISOTROPIC_FILTER=4`)** in `tracing.slang` using ray-differential / elliptical footprints for crisp oblique terrain textures.
  - Optional styled block selection outline.

---

## Final Phase (Deferred Until Visuals Are Dialed In)

- [ ] **NVIDIA NRD denoising** (SIGMA soft sun shadows + REBLUR diffuse/specular).
- [ ] **Anti-aliasing, upscaling & frame generation** (TAA / FSR / DLSS / XeSS).
- [ ] **Performance optimization** (checkerboard GI, fast alpha-only cutouts, secondary ray distance caps, ReSTIR pairwise MIS, tighter buffer formats).
