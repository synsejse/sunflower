# Architecture

Sunflower is a Java 25, Vulkan 1.4 + Slang ray-traced renderer built directly on Minecraft 26.3's native Vulkan backend (`com.mojang.renderpearl.backend.vulkan`). It replaces vanilla world rendering with compute ray queries while keeping vanilla's terrain meshing, texture atlases, overlays, and HUD.

## Frame Flow

```mermaid
flowchart TD
    A["Mesh workers, with SectionMaterialRecorder (materials, overlays, foliage, kinds of glass)"] --> B["Vanilla uploads to UberGpuBuffer"]
    B --> C["SectionBlasManager (builds queued BLASes)"]
    B --> L["LightGrid (emissive blocks, grid built in the background)"]
    X["LevelExtractorMixin (tags entities, adds unseen shadow casters)"] --> Y["DynamicCaptureCollector in submitFeatures"]
    Y --> Z["DynamicScene (vertices, previous positions, BLASes)"]
    C --> W["waving_update_pass.slang + WavingFoliage (moves and refits foliage near the camera)"]
    W --> F["TlasBuilder (camera-relative TLAS + GeometryRecords)"]
    Z --> F
    P["FrameUniforms, SceneEffects, WeatherColumns"] --> SP["sky_palette_pass.slang (colors of this moment)"]
    F --> G["gbuffer_pass.slang (camera rays, refraction, materials, motion vectors)"]
    SP --> G
    L --> G
    G --> S["sun_shadow_pass.slang (1 tinted shadow ray to the sun's disc)"]
    G --> TR["translucency_pass.slang (up to 8 layers, 3 reflected rays)"]
    G --> T["restir_di_temporal_pass.slang (a light from random ones or last frame, 1 ray)"]
    R["Previous frame's reservoirs"] -.-> T
    T --> U["restir_di_spatial_pass.slang (a light from 4 neighbours, 1 ray)"]
    U --> V["gi_diffuse_pass.slang (1 ray, and a shadow ray where the radiance cache knows nothing)"]
    R -.-> V
    V --> RG["restir_gi_spatial_pass.slang (what 3 neighbours have found, at most 1 ray)"]
    U --> VS["gi_specular_pass.slang (1 reflected ray and mostly a shadow ray, glossy surfaces only)"]
    U --> RU["radiance_cache_update_pass.slang (a path from every 25th pixel)"]
    RS["radiance_cache_resolve_pass.slang (last frame's light, by place)"] --> V
    RS --> VS
    RS --> RU
    RU -. "next frame" .-> RS
    G --> TL["translucent_light_pass.slang (lamps and bounced light on water and glass, a layer of every 25th pixel)"]
    TL -. "next frame" .-> RS
    RS --> TR
    G --> AL["air_reach_pass.slang, air_light_pass.slang (sun and lamps in a grid of the air, 2 rays per visible cell)"]
    PA["Previous frame's air"] -.-> AL
    AL --> M["volumetric_pass.slang (half resolution: lightshafts, glow, Nether storm, End beams)"]
    G --> CC["camera_clouds_pass.slang (a march for every 4th pixel)"]
    CH["Previous frame's clouds"] -.-> CC
    S --> SD["FrameDenoisers (NRD's SIGMA)"]
    SD --> K["CompositePass: composite_pass.slang (lighting, fog, clouds, translucency, weather)"]
    TR --> K
    RG --> D["FrameDenoisers (NRD's RELAX, averages over time and neighbours)"]
    VS --> D
    D --> K
    M --> K
    CC --> K
    K --> AA["TemporalAntiAliasingPass: taa_pass.slang"]
    AA --> PP["PostProcessPass (eye adaptation, bloom, tonemap and grading, FXAA, sharpening, vignette)"]
    K -. "debug view" .-> H
    PP --> FW["FrameWarp (waits for the GPU, reads the mouse) + frame_warp_pass.slang (turns the picture, cuts off the margin)"]
    FW --> H["vkCmdCopyImage + DepthCopyPass (reverse-Z depth) + SelectionOutlinePass"]
    H --> I["Vanilla draws text, outlines, breaking, gizmos, text on held maps, HUD"]
```

Everything inside `SunflowerRenderer.render()` runs in a single transient command buffer (`SunflowerVulkanContext.runTransient`), or in two with the [frame warp](#frame-warp). They are recorded right after vanilla clears its main render target and before any render pass opens. `Barriers` has a synchronization2 barrier for each kind of transition on the way, which waits for and flushes only what the next step needs: displaced foliage to BLAS builds, BLAS builds to size queries and the TLAS, the scene to ray tracing, compute pass to compute pass, the finished picture to the copy and draws into vanilla's targets, and those to the block outline. Only the end of the command buffer has a full barrier, as vanilla may do anything next and the next frame reuses scratch memory, foliage, and the sky palette. The sun shadow, translucency, and first ReSTIR passes have no barriers between them, as none needs another, and nor do the passes for diffuse light, the radiance cache, reflections, light in the air, and clouds. Only `restir_gi_spatial_pass.slang` has to wait for `gi_diffuse_pass.slang`, so there is a barrier between them, and all but the radiance cache's pass overlap with the second one. `volumetric_pass.slang` waits for the light in the air and overlaps with `light_change_pass.slang`. The denoiser waits for both and for `light_confidence_pass.slang` in between, which takes two more barriers.

### G-Buffer

`FrameTargets` owns the images between the passes and the reservoirs. They are as large as the traced picture, which is the screen plus the margin of the [frame warp](#frame-warp), except for the volumetrics with half its width and height, rounded up (`Target.divisor`), and the light in the air, a volume of one texel per 8×8 pixels and 64 slices (`Target.depth`). `Frame.size` is that of the traced picture. A `ScreenPass` runs once per texel of its outputs, or per block of them (`Shader.blockSize`). All images have `STORAGE | SAMPLED` usage, stay in `VK_IMAGE_LAYOUT_GENERAL`, and are recreated together on a resize. Together they take about 214 bytes per pixel, the reservoirs another 112, the images of `PostProcessPass` about 27, and those of `FrameWarpPass` 8 once it has turned a picture.

| Image | Format | Contents |
| --- | --- | --- |
| `ALBEDO` | `R8G8B8A8_UNORM` | sRGB texture × tint; alpha is the kind of surface (`KIND_*` in `frame.slang`) |
| `NORMAL_ROUGHNESS` | `R16G16B16A16_SFLOAT` | world-space shading normal, linear roughness (`0` in the sky) |
| `VIEW_Z` | `R32_SFLOAT` | linear view depth, negative in front of the camera, `-1e6` in the sky |
| `MOTION_VECTORS` | `R16G16B16A16_SFLOAT` | previous − current UV, previous − current view depth, `1` on dynamic geometry or the kind of foliage (`encodeFoliage`) |
| `SURFACE_META` | `R8G8B8A8_UNORM` | octahedral geometric normal, sky light, block light |
| `FOLIAGE_SUN_OFFSET` | `A2B10G10R10_UNORM_PACK32` | from foliage to where its sun shadow ray starts, which is where it would be without wind (`packSunOffset`); undefined for all other surfaces |
| `REFRACTION` | `R32G32B32A32_SFLOAT` | how far water has moved the surface, or in the sky turned the ray, and the distance to that water (`0` without any) |
| `TRANSLUCENT_ADD` | `R16G16B16A16_SFLOAT` | light of all translucent surfaces, gamma-encoded, and the distance to the nearest (`0` without one) |
| `TRANSLUCENT_MUL` | `R8G8B8A8_UNORM` | what they leave of the light in the air behind them (RGB) and of the picture behind them (alpha) |
| `EMISSION` | `B10G11R11_UFLOAT_PACK32` | light that the surface gives off, linear |
| `MATERIAL` | `R8G8B8A8_UNORM` | how the surface answers light (`MaterialResponse` in `material_response.slang`) |
| `SUN_SHADOW` | `R16G16B16A16_SFLOAT` | whether nothing solid is in the way of the light from `Frame.lightDirection`, and how much of it arrives per color, through water, glass, and clouds, also above 1 in caustics (`sun_visibility.slang`) |
| `SUN_PENUMBRA` | `R16_SFLOAT` | how wide the shadow's edge is in blocks, for [SIGMA](#soft-sun-shadows) |
| `EMISSIVE_DIFFUSE`, `EMISSIVE_SPECULAR` | `R16G16B16A16_SFLOAT` | light straight from emitters before the surface's color or reflectance, distance to the emitter |
| `LIGHT_SAMPLE` | `R32G32B32A32_UINT`, 1/3 size, kept for a frame | which emitter lit one pixel of every 3×3, and how much (`LightSample` in `light_sample.slang`), see [Light Changes](#light-changes) |
| `LIGHT_CHANGE` | `R16G16_SFLOAT`, 1/3 size | how much of that light has come or gone since the previous frame, and how much light there is or was |
| `LIGHT_CONFIDENCE` | `R8_UNORM`, 1/12 size, kept for a frame | how much of the past the denoiser and the reservoirs may keep |
| `DIFFUSE`, `SPECULAR` | `R16G16B16A16_SFLOAT` | noisy linear radiance of all light except that of sun and moon, and how far away it comes from, for the [denoiser](#denoising) |
| `VOLUMETRICS` | `R16G16B16A16_SFLOAT`, half size | lightshafts or the End's beams, linear, and `1`; in the Nether the storm's gamma-encoded color × opacity, and what it lets through; each texel belongs to the pixel at its corner |
| `LIGHT_FOG` | `R16G16B16A16_SFLOAT`, half size | the glow around emissive blocks, to the fourth power of how bright it looks, as noise has to be averaged before the root; alpha is unused |
| `AIR_REACH` | `R32_SFLOAT`, 1/8 size | how far each column of the [grid of the air](#the-grid-of-the-air) can be seen |
| `AIR_SUNLIGHT` × 2 | `R16G16B16A16_SFLOAT`, 1/8 size, 64 deep | how much light of the sun, the moon, or the End's sky reaches each cell of the grid, per color, and how many frames that is the average of; in turns |
| `AIR_GLOW` × 2 | `R16G16B16A16_SFLOAT`, 1/8 size, 64 deep | light of emissive blocks in each cell, and `1`, or `0` in cells that nobody sees; in turns |
| `CLOUDS` × 2 | `R16G16B16A16_SFLOAT` | the clouds before everything else: their light, gamma-encoded and without the aurora's glow and blindness, and what they let through; the two take turns |
| `CLOUD_RECORD` × 2 | `R32_UINT` | distance to the first of these clouds, how many marches they are the average of, and how much of them a surface hides (`CloudRecord` in `cloud_history.slang`); in turns too |
| `ANTI_ALIASED` × 2 | `R16G16B16A16_SFLOAT` | the scene's linear light after [TAA](#temporal-anti-aliasing), and how many frames it is made of; in turns |
| `DEPTH` × 2 | `R32_SFLOAT` | reverse-Z depth for `DepthCopyPass`; the two take turns, so the frame warp also has the previous one |
| `DEBUG` | `R8G8B8A8_UNORM` | the active debug view, shown instead of the finished picture |
| scene light × 2 | `R16G16B16A16_SFLOAT` | the composite pass' linear light, before post-processing; the two take turns, so the previous one can be compared to |
| reservoirs × 2 | buffer, 20 bytes per pixel | each pixel's emitter, its weight and confidence, and the surface they are for (`di_reservoir.slang`); last frame's and this one's |
| GI reservoirs × 2 | buffer, 36 bytes per pixel | what each pixel's rays have found: a point on a surface or a part of the sky, its normal and light, its weight and confidence, and the surface it is for (`gi_reservoir.slang`); last frame's and this one's |

### Materials

Vanilla's vertices don't say which block they belong to, and its textures hold nothing but colors. Three things fill the gap while a mesh worker compiles a section; `SectionMaterialRecorder` drives them by watching how far vanilla's vertex builders have come. It also runs `OverlayMesher`, which moves vertices instead of marking them.

| What | Where it goes | Written by → read by |
| --- | --- | --- |
| the `SurfaceMaterial` of each quad | a buffer of 16 bits per quad next to the section's BLAS (`SectionMaterialBuffer`) | `SectionMaterials` → `loadMaterial` in `terrain.slang` |
| how foliage takes light and waves | bits of the light word that vanilla leaves at 0 | `FoliageMesher` → `LightWord` |
| water, kinds of glass, ice, and which neighbours are the same glass | the same bits of translucent quads | `TranslucentMaterials` → `LightWord` |

- **Overlays**: Vanilla draws the tinted grass on the sides of a grass block (cutout layer) as a second quad in the same place as the dirt (solid layer), and the later one wins. Both are equally far along a ray, so which one it met used to be up to the BVH. `OverlayMesher` compares the cutout quads of each block with those that the block added before, in both layers, and lifts any that has the same four corners and faces the same way by half a millimetre. The two sides of a plant share their corners too, but face away from each other and stay. Blocks that move and items are lifted by `DynamicScene` in the same way.
- `SurfaceMaterial` is a dense enum that exists twice, in `surface_material.slang` and `SurfaceMaterial.java`. The Gradle task `checkMaterials` fails the build if they differ. Its groups (`isBlock()`, entities, items) are ranges, so the order matters.
- `MaterialClassifier` reads `materials/{block,entity,item}.properties`, which list the names in the game for each `SurfaceMaterial`. Everything else is `Unknown` and looks matte.
- `ipbr.slang` turns a `SurfaceMaterial` and the color of a texel into smoothness, reflectance, emission, and relief. The functions for each group of materials are in `ipbr_ground`, `ipbr_plants`, `ipbr_metals`, `ipbr_crafted`, and `ipbr_entities`, which implement the same module. Their numbers are Complementary's.
- `ShadedHit` in `hit_material.slang` is what any ray makes of a hit, with entity effects and foliage, for the G-buffer, indirect light, and reflections in water alike.

### History

- **Jitter** (`Frame.jitter`) only moves the camera rays (`cameraRay`). Matrices and motion vectors know nothing of it, and `steadyDepth` in `gbuffer_pass.slang` gives vanilla the depth in the middle of each pixel, as its overlays would flicker otherwise. There is none without TAA or with a debug view.
- What the last frame has left behind is told by `Frame.kept` (`Kept` in `frame.slang`), as `Feature` has no bits left.
- UV `(0, 0)` is the corner of pixel `(0, 0)`, which is at the bottom left. `prevUV = uv + motion.xy`.
- Previous positions are relative to the *previous* camera. `FrameUniforms` (previous matrices) and `DynamicScene` (previous vertices) each remember that camera. Both take it from `cameraRenderState.pos` exactly once per traced frame, and only `SunflowerRenderer.resetHistory` clears them, together: on disconnect, a level change (portals), and `F7`. The radiance cache starts over with them.
- The eye and the view axis come out of the projection matrix, so view bobbing, hurt tilt, and nausea are part of the motion vectors and of `viewZ`.
- A resize only invalidates the images: `hasHistory` is `0` for one frame, while motion vectors stay valid because they don't depend on the resolution.
- Reservoirs are only reused if the previous frame wrote any (`hasReservoirHistory`), and only where the previous surface is the same one by depth (5 %) and normal (0.9). Those of [ReSTIR GI](#restir-gi) have a flag of their own (`GiReservoirHistory`), and also start over when someone sets the clock: the more `Frame.cloudLightChange` there is, the fewer frames they count for. Both kinds count for less where [the light has changed](#light-changes), and on the player's hands while the camera moves or turns (`confidenceLimit` in `reservoir_history.slang`): half a block of movement, or half a radian, is all that their past may span, down to 2 frames.
- Clouds have a history of their own, see [Clouds](#clouds). It also ends when the altitude of the clouds changes, when someone sets the clock, and with a teleport over 32 blocks. Rain and changes of the sky's color shorten it (`Frame.cloudLightChange`).
- The [radiance cache](#radiance-cache) remembers light by place, so that neither the camera nor a teleport or a resize matters to it. It starts over when someone sets the clock (`FrameView.timeJumped`), or after a frame without it.
- The sky moves as if infinitely far away. What was behind the previous camera points outside of the image.

### Emissive Lights

`LightGrid` looks through a section's blocks whenever vanilla sets its mesh, even to an empty one, at most 1 ms per frame. Sections whose palette has no light-emitting state are done at once. Emitters that fill their whole block, like glowstone and lava, only count if some neighbour lets their light out. When emitters change or the camera has moved 8 blocks, `LightGridBuilder` lays out a new grid on a background thread, which each frame in flight uploads once.

The grid has 32×16×32 cells of 8³ blocks. Emitters are grouped into clusters of 4³ blocks, and each cell lists all clusters that reach into it as an alias table, weighted by power over squared distance. Drawing a light therefore takes constant time and knows its exact probability, no matter whether there is one torch or a lake of lava. A hash table finds the emitter of a block, for glow and for lights picked in earlier frames: these are remembered by a key made from the block's world position, which survives a new grid.

1. **Temporal pass**: draws 8 lights from the grid and 4 of entities (`drawEmitters` in `light_candidates.slang`), keeps one in proportion to the light it would give, and drops it if a shadow ray finds it hidden. Then picks between that one and last frame's, whose confidence is capped at 20 frames. Unlike ReSTIR GI it looks its past up in the pixel's own place: from a neighbour's place came four times as many picks that are hidden here, which show as dark specks, and nothing got smoother for it.
2. **Spatial pass**: picks between the pixel's own light and those of up to 4 neighbours within 24 pixels on the same plane, weighted by the balance heuristic over all their surfaces, and traces a last shadow ray. Its result isn't fed back into the history, but one pixel of every 3×3 keeps it for a frame, see [Light Changes](#light-changes). Neighbours count for less the longer a pixel's own history is.

Shadow rays end at the cube that encloses what glows in a block, so lamps don't stand in their own light. The points they go to are spread over a sphere in that cube, which makes the shadows soft. The held light isn't in the grid; it is an extra candidate for every pixel (`HELD_KEY`) except for those of [hands](#hands), which are too close to it. Nor are the up to 31 lights of `EntityLights`, which keep their slots for as long as they exist so that reservoirs can refer to them.

The light of a torch comes from within its flame, so texels that glow get no light of lamps on top of that (`shareBesideGlow`). For what else is that close, such as the frame of a lantern, light grows no brighter within half a block (`FULL_LIGHT_DISTANCE`).

### Light Changes

RELAX averages half a second and the reservoirs 20 frames, so a lamp that is broken would fade and one that is placed would take as long to arrive. Three steps find out where the light of emitters has changed, after the temporal gradients and the denoiser confidence of NVIDIA's RTXDI ("Computing Denoiser Confidence Inputs using RTXDI"), in code of our own:

1. **Keeping** (`restir_di_spatial_pass.slang`): in every square of 3×3 pixels, one that changes from frame to frame (`sampledPixel`) writes the emitter and point that lit it, its weight, and how bright the light was where it arrived to `LIGHT_SAMPLE`. That is without the angle of the surface (`arrivingLight`), as each frame's jittered ray meets another texel's normal. A hidden emitter is kept with a light of 0. The player's hands keep nothing.
2. **Comparing** (`light_change_pass.slang`, a thread per square): finds the pixel that was last frame's kept one, by its motion vector, makes sure with the reservoir's normal and depth that it is the same surface, and lights it with the kept pick again, with one shadow ray. An emitter that is gone gives nothing. That catches lamps that were broken, dimmed, moved (the held one and those of entities) or hidden, and ones that come out from behind something where a pixel had picked them all the same. What is new can't show that way, so `LightGrid` marks emitters that the grid before didn't have (a word per emitter, valid for the grid's first frame, `NEW_GRID_WORD`) and a light that the player has just taken into its hand (`NEW_HELD_LIGHT_WORD`). Light of such a pick of this frame counts as changed in full. The result is the change and the brighter of all diffuse light now and before.
3. **Confidence** (`light_confidence_pass.slang`, a thread per 12×12 pixels): sums both over 16×16 squares with a tent, so that the changes of single picks only count by their share of the light around them, and turns the share into `(1 − share)⁸`. It then mixes in last frame's value from where the motion vector points, to the power of ¼ so that low values last a few frames: the frames right after a change are the noisiest.

`FrameDenoisers` gives `LIGHT_CONFIDENCE` to RELAX as both of its confidence inputs (`CommonSettings::isHistoryConfidenceAvailable`, for which `nix/nrd.nix` builds NRD with `NRD_SUPPORTS_HISTORY_CONFIDENCE`), which multiplies how many frames it may average. The temporal passes of ReSTIR DI and GI multiply their confidence with last frame's image (`lightConfidence` in `reservoir_history.slang`, valid with `Kept.LightConfidence`). Without that, a pick that says "nothing here" held a new lamp back for 20 frames, and the pick of a lamp that is gone dimmed all others.

The setting `lightChangeDetection` switches all of it off except for the kept picks. `DebugView.LIGHT_CHANGE` shows the confidence.

### Indirect Light

`gi_diffuse_pass.slang` traces a diffuse ray (cosine distribution) and `gi_specular_pass.slang` a reflected one (visible GGX normals), unless the surface is matte or a plant. Each adds its part of ReSTIR DI's result, or leaves that to `restir_gi_spatial_pass.slang`, and runs if `composite_pass.slang` reads its image. `gi_bounce.slang` lights what either of them hits: it picks the sun (or moon) or one emitter, out of 4 from the grid, 2 of entities, and the held one, by brightness for a single shadow ray. All light that reached the hit on longer ways comes from the [radiance cache](#radiance-cache), or from vanilla's sky light level without it. Emitters are drawn like those of the first ReSTIR pass; `ILightTarget` is what the two do differently. Light is divided by π throughout, so that `color × light` is what leaves a surface.

- They are two passes because of their registers. A shader that can also reflect the sky and its clouds needs 120 vector registers on an RX 9060 XT, which leaves room for 12 waves per SIMD, while `gi_diffuse_pass.slang` gets by with 96 and has the full 16. That alone makes it 15 % faster. For the same reason `Reflector` works out a surface's own light before it traces the shadow ray: until then, color, emission, and added glow take 7 registers instead of 3.
- Hits get their whole Integrated PBR+ material, although only its color and glow count. The driver drops all that is only about smoothness and reflectance: removing it from the source gives the same machine code statistics.
- Diffuse rays ignore the glow of emissive blocks, because ReSTIR already has their light. Reflected rays see it on smooth surfaces, while ReSTIR provides the highlights on rough ones (`directSpecularShare` fades between roughness 0.2 and 0.4).
- Both images hold linear RGB light without the surface's color or reflectance, so that the [denoiser](#denoising) doesn't blur textures. `composite_pass.slang` multiplies them by the surface's color and reflectance. With Integrated PBR+ that follows `material_response.slang`, otherwise `specularReflectance` in `brdf.slang`.
- Rays that leave the world count as sky only on surfaces that have some sky light. Underground they have only found a chunk that isn't loaded.
- These rays see no translucent surfaces and no fog. Their shadow rays do, so that light through stained glass is tinted here too.

### ReSTIR GI

Instead of showing what its one ray of this frame has found, each pixel shows something picked from what its rays of about 20 frames and those of its neighbours have, in proportion to the light that it would give (`restirGi`, `gi_reservoir.slang`). Its brightness is the average of all of them, so only the color and the visibility of a single sample are left as noise. The steps are those of ReSTIR DI:

1. **Temporal pass**, the end of `gi_diffuse_pass.slang`: picks between the new sample and last frame's, whose confidence is capped at 20 frames. Points are relative to the camera, so `cameraDelta` moves them along; those in the sky are directions and stay. The old one comes from another pixel nearby, which is another one every frame: `swapped` in `reservoir_history.slang` mirrors the squares of an 8×8 grid that lies elsewhere each frame, so every pixel is some other's source ("permutation sampling" in RTXDI). A surface that the camera moves towards covers more pixels each frame, so several start from the same pick and stay alike for as long as it is remembered, which the denoiser takes for detail: grain on a plain floor was 0.8 % of its brightness while walking and 0.3 % standing, and is 0.3 % in both now. If that pixel is of another surface, the pixel's own place is next. Picks older than 30 frames are dropped (`GiReservoir.age`). There is no ray for the old one. Where the new sample is of the sky and wins, a ray finds out how glass and water tint it.
2. **Spatial pass** (`restir_gi_spatial_pass.slang`): picks between the pixel's own sample and those of up to 3 neighbours within 20 pixels on the same plane. If it picks a neighbour's, one ray checks whether that can be seen from here, through glass and water if it is of the sky. If it can't, the pixel's own sample takes its place, without another ray.

- **No change in brightness**: `diffuseDensity` in `gi_bounce.slang` is exactly how likely a direction is to come out of `sampleCosine` and `aboveSurface`, and also how much its light counts over π. With nothing to reuse they cancel out, which leaves the light of the ray itself.
- **Pairwise weights**: each neighbour is weighed against the pixel itself alone, as if it had the confidence of all neighbours, and counts by its share of that ("pairwise MIS", Lin et al.). Where all densities are the same, as for the sky, that is exactly the balance heuristic. It takes 3 densities per neighbour instead of one for each pair, and only one neighbour has to be in registers at a time. The acceptance of all three comes first, as the sum of their confidences goes into every weight.
- **Own samples need no ray**: the pixel's own rays have met nothing on the way, at most some frames ago. In case a block has been placed there since, each 8×8 group checks them every 4th frame, and takes out of the history what is hidden by then (`weight = 0`, the only thing that the spatial pass ever writes there). Only solid blocks count: leaves and grass that the wind has moved into the way would leave black dots, 1 % of all pixels of a forest.
- **Weights are by area** around the point that a ray has met, or by solid angle in the sky. A point is worth the same area from everywhere, so the Jacobian of a shift to another surface, `(cos_x / cos_q) · (d_q² / d_x²)`, is part of `GiSample.densityOn` and never has to be multiplied by. It is only worked out to turn down samples where it is above 10 or below 0.1, as it is for points that are closer than 0.05 blocks or seen edge-on. The weights know about these limits, so what neighbours may not offer counts fully for the pixel itself.
- **Neighbours count for a twentieth** once a pixel has 20 frames of its own, and fully where it has just come into view. Next to a block they see light that the pixel doesn't, and the other way round. No weight knows about that, as it would take a ray for each pair.
- **Plants** only reuse their own samples: neighbouring pixels are rarely on the same blade.
- **The sky's samples** are stored without the tint of glass and water, as neighbours see them through other parts of a window. The tint for the pixel itself takes the place of the normal (`GiSample.ownTint`), which the sky has none of. The ray to a neighbour's sample finds its own tint on the way (`wideShare`), and blurs cutout textures just like those of `gi_diffuse_pass.slang`, or leaves would have their holes in other places.
- **Registers**: both passes need 96 vector registers, which leaves room for all 16 waves per SIMD, and no scratch memory. `gi_diffuse_pass.slang` only just does: the surface is loaded a second time after tracing rather than kept, and what is left of the hit while its shadow ray goes is a vector and a packed normal.
- The radiance cache neither reads nor writes any of this. It traces its own rays, so that the two can't feed each other.

### Radiance Cache

The light that falls on the surfaces around the camera, remembered by place (`RadianceCache`, `radiance_cache.slang`). A ray that ends on a surface finds it lit already, by everything that has reached it on any number of bounces, and needs no shadow ray of its own. Cells hold light before it meets the surface's color, the direct part apart from the indirect one.

- **Cells** are cubes of half a block, 1 block from a distance of 32 on and 2 from 96, for each of the six sides a surface may face, and foliage and translucent blocks apart from the rest. They lie on a grid of the world, so they stay where they are when the camera moves. Positions are moved 0.01 blocks into the surface first: both sides of a wall one block thick are in different cells and face different ways, and no light gets through.
- **Table**: 2¹⁶ buckets of 8 cells. The 42 bits of a key are split into the bucket (hashed, but reversibly) and the tag, so a match is certain and needs one look at 8 neighbouring tags. A cell that finds its bucket full stays without a place and counts as unknown. `cacheEntries` (13 MB) only changes in the resolve pass, so everything else reads it without barriers. `cacheSamples` (19 MB) collects what `radiance_cache_update_pass.slang` and `translucent_light_pass.slang` find in fixed point with 32-bit atomics, at most 32 samples per cell and frame.
- **Update** (`radiance_cache_update_pass.slang`): one path for every 5×5 pixels, along a diffuse ray from the visible surface to a hit with a shadow ray, and one more ray from there (`light_path.slang`). The hit's cell gets both parts of its light. The visible surface's cell gets what the path brought back, along with the sun shadow and ReSTIR's light that earlier passes have found, up to about 16 times a frame. The last ray relies on the cell it meets, which is how light gets another bounce further each frame. A cell never gets its own light back as if it were new, and colors count as 0.9 at most, so the sum always ends.
- **Resolve** (`radiance_cache_resolve_pass.slang`): averages the samples into the entries at the start of the next frame, next to the G-buffer pass. A cell's history counts as at most 48 samples or 12 frames. Cells without a sample for 100 frames make room for others.
- **Light that goes out**: surfaces that light each other would keep a lamp's light for seconds. Each cell therefore also has the brightness of its direct light over the last 3 frames (`CacheEntry.recentShare`). Once that falls below a third of the average, the cell starts over and counts as unknown for 16 frames, by when its neighbours have done the same. Cells that few samples find a lamp from miss it for some frames all the time. So each one also knows how far its samples are apart (`CacheEntry.scatter`), and the more that is, the more samples count as recent. Without that, cells would start over at random, which shows as black flashes in reflections.
- **Water and glass**: `translucent_light_pass.slang` adds to the cells of translucent blocks, see [Translucency](#translucency).
- **The sun apart**: Each cell also has the luminance of the sun's part of its direct light. Reflections in water and glass trace the sun themselves, for sharp shadows, and take the rest from here (`CachedLight.besideSun`).
- **Reading it**: `gi_diffuse_pass.slang` takes the whole light of cells with at least 16 samples and traces the shadow ray for all others, which fall back on vanilla's sky light level. `gi_specular_pass.slang` would show the cells in what it reflects. So it only takes the whole light where the reflection is blurrier than a cell, and otherwise traces direct light and takes just the indirect part, from a randomly shifted place to blend neighbouring cells.
- Entities and block entities only read it, as they would leave their light behind when they move.
- The update is a pass of its own because of its registers: together with `gi_diffuse_pass.slang` they would need 144 instead of 96, which costs that pass 6 of its 16 waves per SIMD.

### Denoising

`FrameDenoisers` gives `DIFFUSE` and `SPECULAR` to RELAX from NVIDIA's NRD after all passes that light the scene, and `composite_pass.slang` reads its images instead. RELAX is the one of NRD's denoisers that is made for light from ReSTIR. It averages over time, then over neighbours with a similar depth, normal, and roughness. Each of the two kinds of light can be switched off, and takes neither time nor memory then (`RELAX_DIFFUSE`, `RELAX_SPECULAR`, or `RELAX_DIFFUSE_SPECULAR`).

- **Inputs**: `VIEW_Z`, `NORMAL_ROUGHNESS`, and `MOTION_VECTORS` as they are in the G-buffer. NRD wants a camera that only turns and moves, and a plain projection. `CameraView` therefore splits its matrix into `worldToView` and `viewToNrdClip`, whose second row is negated because row 0 is at the bottom.
- **Light**: `denoisableLight` in `color.slang` keeps NaN and extreme values out, which would spread. `withEmissiveLight` in `gi_bounce.slang` adds the light of emitters to the indirect light and mixes their distances by brightness, at most half from the emitter. The distance tells RELAX how sharp the light may be.
- **No blur before the average** for diffuse light (`NrdRelaxSettings`). RELAX's default of 30 pixels blurred the shadows of lamps away, and ReSTIR's light is clean enough without it.
- **History** is half a second, and 0.1 s for the fast one that limits it when light changes. NRD counts frames, so both follow the frame rate. It starts over wherever ReSTIR's does: on a resize, a new world, a teleport, and when the clock jumps.
- **Light changes**: where `LIGHT_CONFIDENCE` is low, RELAX keeps that much less of both of its histories, see [Light Changes](#light-changes). An NRD that was built without that input ignores it.
- **Binding**: one push descriptor set per dispatch, as `nix/nrd.nix` merges NRD's register spaces into one. That takes up to 28 of the 32 descriptors that Vulkan 1.4 guarantees.

### Soft Sun Shadows

`sun_shadow_pass.slang` sends its ray to another point of the light's disc each frame, along the same low-discrepancy sequence as all other rays (`spatiotemporalNoise`, in turns of 8 frames, which is what SIGMA averages at most). Where that point is below the surface's horizon, the ray goes to the light's middle. `FrameDenoisers` gives the result to SIGMA, which blurs each pixel by the width of its penumbra.

- **The nearest blocker counts**: the penumbra grows with the distance to it, so these rays look for the closest hit, unlike all other shadow rays.
- **Tints** of water and glass go through SIGMA as a color (`SIGMA_SHADOW_TRANSLUCENCY`). It stores them with 8 bits per channel, so caustics are scaled down by `MAX_SHARE` and back up (`sun_visibility.slang`).
- **Sharp again**: without `softSunShadows` or without NRD, the ray goes to the light's middle and `composite_pass.slang` reads `SUN_SHADOW` itself.

### Translucency

`translucency_pass.slang` collects the 8 nearest translucent surfaces on the way of a camera ray (`translucent_rays.slang`), lights each by a ray to the sun and by the [radiance cache](#radiance-cache), and traces reflections for the nearest 3. It lays them and the fog in between over each other gamma-encoded, as `AirLayer`s, for the composite pass to put over the opaque surface. `water_glass.slang` has the looks of water and glass, and the tint that they give to light on its way through.

A few rays per pixel for lamps and bounced light would be too noisy on something this clear, and another denoiser too slow. So water, glass, ice, slime, and honey have cells of their own in the radiance cache:

- **Finding it** (`translucent_light_pass.slang`): one of the layers in front of one of 5×5 pixels traces a shadow ray to a lamp, picked from 8 of the light grid and 2 of entities, and a path to a random side for bounced light. It also follows its reflection, for cells that only show there. That takes 0.15 ms at 2560×1440.
- **Both sides count** (`translucent_light.slang`): light from behind shows at half its strength, except through tinted glass. So a lamp makes the glass before it glow, and the lake above it.
- **Reading it** (`lightBesideSun` in `radiance_cache.slang`): `translucency_pass.slang` blends the four nearest cells, for what it looks at and for what is reflected, so neither noise nor edges are left. Cells with less than 16 samples fade to vanilla's light levels.
- **The light in the player's hand** moves too fast for the cache and is worked out per pixel, without a shadow (`heldLightThrough`).
- **Vanilla's light levels** still light particles, whatever is held, and mobs in reflections.

The G-buffer pass bends camera rays at the first water surface and traces on from there, so what lies in `VIEW_Z` is the refracted surface, with the offset in `REFRACTION`. Shadow rays go on through translucent surfaces and collect their tint, those towards the sun also caustics under water. Only those of the first ReSTIR pass and of the glow in the air meet nothing but opaque ones, and lightshafts make do with the nearest translucent one.

### Sky

`sky.slang` serves everything that sees the sky. All its light is over π, like the rest.

| Function | Used for |
| --- | --- |
| `skyWithDisc` | camera rays |
| `reflectedSky` | reflected rays, with the discs on smooth surfaces |
| `skyLightFrom` | diffuse rays; without the discs, which would give fireflies |
| `skyAmbient` | a whole hemisphere at once, at ray hits and without indirect light |
| `celestialLight` | direct light from `Frame.lightDirection` |

- **Gamma space**: the colors and formulas in `atmosphere.slang`, `sky.slang`, `fog.slang`, and `celestial.slang` are Complementary Unbound's, which mixes colors gamma-encoded (2.2). They stay in that encoding until the end of a formula. `celestialLight`, `skyLightFrom`, and `reflectedSky` return linear light for the rays.
- **Calibration**: direct light is `(light + ambient)^2.2 − ambient^2.2` and ambient light `ambient^2.2`, so that a sunlit surface is as bright as in Complementary. `skyLightFrom` is half that ambient light and half the visible sky, scaled to the same average.
- **Once per frame**: whatever depends on nothing but the time, the weather, and the place is worked out by `sky_palette_pass.slang`, a dispatch of one thread that writes the uniform buffer `SkyPalette` (256 bytes).
- **Biome and weather inputs**: `Atmosphere` computes what Iris' custom uniforms hold (`noonFactor`, `rainFactor`, `inDry`, …) and smooths them with the same half-lives.
- **Handover**: `Atmosphere` switches `lightDirection` from sun to moon when the sun has just set, where `lightStrength` is 0 for both.
- **Tilted path**: sun and moon circle around an axis 40° off the north–south one (`Atmosphere.ORBIT_TILT`).
- **Clouds and night sky**: `clouds.slang` marches through the clouds, see [Clouds](#clouds). `night_sky.slang` adds stars, nebulae, aurora, and rainbows.
- **Highlights**: with Integrated PBR+, `celestial_highlight.slang` draws those of sun and moon on everything, also on water. Without it, `mirrorShare` hands the sun's highlight from the composite pass over to reflected rays below a roughness of 0.2, where these see the disc itself.
- **Nether**: without a sky, its haze lights surfaces along the diffuse rays (`throughHaze`), more the farther they get. This leaves corners darker.

### Clouds

`clouds.slang` has the layer itself, Complementary's noise in 4 octaves, and marches through it in steps of 32 blocks, or 64 for reflections. Where the steps fall is random, so a single march is noisy. Complementary leaves that to its TAA. `camera_clouds_pass.slang` averages up to 16 marches of a pixel over time instead, without touching the rest of the picture:

- **A quarter of the pixels** takes a new march each frame, in turns within blocks of 2×2. A thread has a whole block: with one thread per pixel, three of four lanes would wait for the marching one, and nothing would be saved. The frame's noise moves on by 0.619 from one turn of a pixel to the next, so that its marches are spread evenly.
- **All of them** take over last frame's average from where the clouds were then. `PreviousPlace` follows the camera, the wind (`Frame.cloudSecondsPassed`), and the fact that each ray samples the noise a step ahead of itself (`cloudOffset`), without which clouds would seem too near by a quarter.
- **Edges stay sharp** because a pixel only shares the past of those that see about as much of the clouds (`CloudView`): whether a surface ends the ray within the layer, where, and how far that surface has vanished in the sky. Pixels without any such neighbour march up to 4 times at once, and all pixels up to 8 times, with about 24 samples, if there is no last frame. Pixels behind whose surface all clouds lie are done at once.
- **Near clouds** don't have a single distance: a step farther along the ray they move by fewer pixels. The larger that difference is, the fewer marches of the past count (`MAX_SPREAD`), or they would be drawn out into streaks while flying through them.
- **Rounding**: a half-float image cuts off the bits it can't hold. As an average goes through it every frame, that would darken the clouds by 1 %, so `roundToHalf` rounds to the nearest value first.

`composite_pass.slang` applies blindness, the aurora's glow, and the haze of snowstorms and sandstorms, which need nothing but the average. Reflections take a single march without history (`reflectedClouds`).

### Hands

Vanilla draws the player's hands over the finished picture with a single light level. Here they are part of the scene instead (`tracedHands`):

- **Capture**: As soon as the traced view is known, `SunflowerRenderer.captureHands` has vanilla submit them once more, through `GameRendererMixin` (`HandSubmitter`), into the `DynamicScene`.
- **Placement**: Shrunk to 0.3 around the eye, they look the same but reach no farther than the distance that the player keeps from walls, so they are never in one. Vanilla's field of view for them is a fixed one; `CameraView.fromOverlay` moves the finished vertices so that they land on the same pixels, and leaves the normals alone.
- **Own instance masks** (`MASK_HAND`, `MASK_HAND_TRANSLUCENT`), which only camera rays meet. They are inside of the player's body, so their own rays skip `MASK_SHADOW_ONLY`, which has that body.
- **Marks**: The G-buffer gives them `MOTION_HAND` in the alpha of the motion vectors (`VisibleSurface.isHand`) and a depth of 1 (`NEAR_PLANE_DEPTH`), so that no outline shows through them and the frame warp leaves them in place. `translucency_pass.slang` sets that depth where they hold glass.
- **Held light**: Its place in the world has nothing to do with where the torch is on screen, so `heldLightOnHand` lights hands without any rays, and ReSTIR DI leaves it out for them.
- **What vanilla still draws**: Its own pass runs as before, but into `DynamicScene.overlayCollector`, which only lets text through, such as the names on maps.

### Temporal Anti-Aliasing

`TemporalAntiAliasingPass` (`taa_pass.slang`) averages the composite pass' linear light over up to 24 frames. Their camera rays go through 16 points of each pixel (Halton 2, 3).

- **This frame's color** is that of 3×3 pixels, weighed by how near their rays passed the middle of the pixel. The history is read with a Catmull-Rom filter, which doesn't blur it more with every frame.
- **Motion** is that of the nearest surface within 3×3 pixels, so that edges move along with what they belong to.
- **What has changed** is told by the mean and deviation of the 3×3 pixels, in YCoCg. An average that is off by more than 2.5 deviations is pulled back, or 1.25 from 8 pixels of motion per frame on, and then counts as fewer frames. The wide limit keeps leaves from shimmering, the narrow one keeps moving things from leaving a trail.
- **Light is compressed** by `1 / (1 + luma)` while it is averaged, as a single bright sample would outweigh all others.

### Fog and Volumetrics

Whatever has a closed form is worked out per pixel in `fog.slang`; only what needs to be marched goes through the half-resolution `volumetric_pass.slang`. What light reaches the air is found before that, in a grid.

#### The Grid of the Air

`air_grid.slang` divides the first 188 blocks before the camera into columns of 8×8 pixels and 64 slices, thin ones up close. `air_light_pass.slang` keeps for each cell how much of the sun or the moon reaches it, and how much glow there is from emissive blocks:

- **Places, not pixels**: a cell's average comes from where its part of the world was in last frame's grid, so it stays right however the camera moves. An average of finished pixels would need one distance for all the light along a ray, and leave trails and grain at edges.
- **Nothing that depends on the view** is in it, such as how strong shafts are or the tint of water before them. So it stays valid when the camera enters or leaves water.
- **Samples**: a point of the cell each frame with a shadow ray to the sun. For the glow, 8 drawn emitters are integrated along the cell's depth, and one ray to one of them decides about their shadows. Sunlight averages 16 frames and glow 32. Cells that have just come into view take 4 samples at once.
- **Glow evens out** between neighbouring cells, as each frame reads its average up to half a cell aside. That is what a moving camera does anyway.
- **Dim lights glow dimly**: `BlockEmitters` limits the haze of a block by its light level. Emitters are drawn by the light they cast, so one with far more haze than that, such as a mushroom at level 1, would show as bright specks.
- **Hidden cells are empty**: `air_reach_pass.slang` finds how far each column can be seen, and cells behind that trace nothing, which more than halves the cost. Their alpha is 0, so that they don't darken what is sampled between them and others (`filledShare`).

| Part | Where | How |
| --- | --- | --- |
| Distance haze | `fog.slang` | exponential, thinner with the height of the surface above Y = 63; in the colors of the sky above and below the horizon |
| Cave fog | `fog.slang` | `caveFactor` of the camera |
| Border fog | `fog.slang` | into `skyGamma` of the same direction, so that it meets the sky without a seam |
| Water, lava, powder snow, blindness | `fog.slang` | exponential, instead of the above or on top |
| Lightshafts | `volumetric_pass.slang` | adds up the slices of the grid, and one step beyond it without shadows; smoke is three octaves of noise for every 4 slices |
| Colored light fog | `volumetric_pass.slang` | adds up the slices of the grid up to 128 blocks |
| Nether storm | `dimension_volumes.slang` | a step every 8 blocks through noise, no rays |
| End beams | `volumetric_pass.slang`, shape in `dimension_volumes.slang` | 46 steps with the light of the grid, 15 more without |

- **An emitter's glow** follows the steady state of Complementary's flooded light, `exp(−0.648 r) × 0.396 / r`. It is integrated over a piece of the camera ray at 4 points that are evenly spaced in `asinh`, and the point for the shadow ray is drawn in proportion to it.
- **Entering or leaving water, lava, or powder snow** makes the averages of the clouds and TAA start over (`sameMedium` in `FrameUniforms`). Under water, the sky that clouds fade into is too bright until the composite pass dims it, so their average would show as a pale ghost above the surface.
- **Upsampling**: `composite_pass.slang` blends 6×6 texels with a tent filter, leaving out those more than about 6 % off in depth. Where none is left, it takes the one closest in depth.
- **Order, back to front** (`throughAir` in `composite_pass.slang`): the lit surface is gamma-encoded, then come the fog, the clouds and the translucent surfaces with the fog in front of them (whichever is farther away first), the rainbow, the Nether's storm, the light fog, and rain or snow, all mixed in that encoding. Lightshafts and beams are added to the decoded, linear result.
- **World-anchored noise** comes from Complementary's own noise image (`NoiseTexture`, `noise_texture.slang`), and the waves of water from its `cloud-water.png`, as their shapes depend on them. **Both belong to Complementary and must not be redistributed**, see the README. The noise uses `Frame.cameraWorldPosition`, which repeats every 64,000 blocks to stay exact in floats.
- **Scene-aware shafts**: `LightshaftSense` samples the heightmap where Complementary samples its shadow map, 15 times a second, and moves `Frame.lightshaftSense` by the same small steps.

### Post-Processing

`PostProcessPass` turns the scene's linear light into the finished picture and owns every image from there on. Debug views skip it, so that they show exact values.

1. `eye_adaptation_pass.slang` sorts the brightness of 64 × 64 places into a histogram, and averages it without its darkest 30 % and brightest 5 %. The exposure moves towards the one that would make this as bright as such surroundings usually are, as far as the strength in the settings allows. These usual values (`usualBrightness`) depend on the sun, rain, the sky light at the camera, and the dimension, and were measured in pictures that looked right. Without them, nights would turn gray. The exposure stays in a buffer on the GPU (`EyeAdaptation`), and covers half of the way in 0.35 s when it gets darker and in 1.1 s when it gets brighter. A single group, 0.01 ms.
2. `bloom_extract_pass.slang` halves the scene, brighter where the air is thick (`bloom_fog.slang`), and `bloom_downsample_pass.slang` halves the result further, down to a pyramid of mips.
3. `bloom_blur_pass.slang` blurs six of them into tiles of one image.
4. `post_grade_pass.slang` mixes the bloom in, applies the exposure, and then Complementary's tonemapping and color grading. Alpha is the luma of the result.
5. `fxaa_pass.slang` looks for edges in that, and shifts the pixels along them towards the other side. Thin details get a light blur.
6. `post_final_pass.slang` sharpens, more so after TAA, darkens the corners, and dithers. The result goes to vanilla's main target and to the selection outline. It is written to two images in turns, so that the frame warp has the last picture too.

### Frame Warp

Experimental. `SunflowerRenderer.render()` splits the frame in two if `FrameWarp.begin` finds a camera that the mouse turns: first person, mouse grabbed, no screen, no debug view.

1. **First submit**: everything up to the finished picture. `EarlySubmit` ends vanilla's open command buffers, submits them with a timeline semaphore of its own, and waits for it (5 s at most). Vanilla's rings of command pools, transient memory, and deferred destruction don't move on, because this is still the same frame to them. The semaphore for acquiring the swapchain image isn't involved, as vanilla only waits for it when it presents.
2. **Late latch**: `LateLatch` adds what `MouseHandler` has accumulated to the mouse events that still wait in SDL's queue, and applies vanilla's sensitivity and its limits of pitch and yaw. It only *peeks* at the events. Vanilla applies the same movement to the player before the next frame, so nothing is turned twice or lost.
3. **Second submit**, part of vanilla's normal one: `frame_warp_pass.slang`, the copy to vanilla's main target, `DepthCopyPass`, and `SelectionOutlinePass`, all for the turned view. The traced picture is only copied as it is if there is no margin, lead, or movement.

- **Margin**: `FrameWarp.tracedPixels` adds the same whole number of pixels on both sides, and `CameraView.widened` shortens the focal length by as much. A pixel covers the same angle as without, so mip levels and everything else measured in pixels stay the same, and a picture that isn't turned is cut out pixel by pixel. The vignette is drawn around the part that shows.
- **The margin only depends on settings.** With a screen open, in third person, or with the cinematic camera, there is a single submit and no lead, but the images stay as large as they are and the same shader cuts out the middle. New images every time that someone opens their inventory would cost far more. They are only made anew for another window size, margin, or debug view, and with `F8`.
- **Lead**: `TurnPredictor` follows how fast vanilla's camera turns, and `FrameWarp.begin` traces ahead by that speed times how long the last frame took from there to its late latch, times the setting, at most 12° sideways and 8° up or down. It drops to nothing as soon as the mouse stops or turns around. Only the traced `CameraView` gets it, never the player. `FrameUniforms` remembers that view as the previous one, so motion vectors are exact, and the warp turns from it to the latched one, so a wrong guess leaves no trace but the edge that it missed.
- **Culling**: vanilla leaves out entities, block entities, and particles that its camera doesn't see. `CameraMixin` widens that to everything that may be traced.
- **Only rotation**: the eye stays where it was, so a pixel's ray alone decides where it lands, and no surface gets in front of another. Depth is only needed to write the turned one and to find things in the last picture.
- **Edges, in this order**: the traced picture with a Catmull-Rom filter; the last picture as it was traced, found by stepping through its depth as the camera may have moved; what is inside of the edge, mirrored, stretched, and blurred along it. Each fades into the next over 12 pixels.
- **Vanilla's overlays** have uploaded their vertices and view rotation long before, so `FrameWarp.turnVanilla` replaces the projection matrix instead. The HUD sets its own afterwards.
- **The player's hands** are traced with everything else but must not turn. The warp knows them by their depth of exactly 1, which no surface of the world has, and leaves them where they are. What they hid before the turn is made up from what is beside them (`besideHand`).
- **History is untouched**: motion vectors, reservoirs, and the previous picture all belong to traced views, never to turned ones.

## Package Layout

```text
src/
├── main/java/com/synsenetwork/sunflower/
│   └── Sunflower.java                    # Mod ID & logger
├── client/java/com/synsenetwork/sunflower/client/
│   ├── SunflowerClient.java              # Lifecycle hooks, F7/F8/F10 keys, BEFORE_RENDER_PASS hook
│   ├── config/                           # YetAnotherConfigLib config, settings screen & Mod Menu hook
│   ├── mixin/                            # Hooks into vanilla, in folders like its packages
│   ├── vulkan/                           # Vulkan 1.4 on vanilla's device
│   │   ├── memory/                       # Buffers and images from VMA
│   │   ├── pipeline/                     # Compute and graphics pipelines, descriptors, SPIR-V
│   │   └── acceleration/                 # Acceleration structures and how they are built
│   ├── nrd/                              # NVIDIA NRD through Java's foreign function API
│   ├── scene/                            # What rays meet: the TLAS
│   │   ├── section/                      # Terrain: BLASes, quads, materials, off-screen scheduler
│   │   ├── dynamic/                      # Entities and all else that vanilla submits each frame
│   │   ├── foliage/                      # Kinds of foliage, and how it waves
│   │   ├── light/                        # Emissive blocks and entities, light grid
│   │   └── material/                     # Materials and textures
│   └── render/                           # Renderer and its passes
│       ├── frame/                        # Images, uniforms, and camera of a frame
│       ├── environment/                  # Sky, air, weather, and noise
│       ├── lighting/                     # Radiance cache and denoisers
│       ├── post/                         # From linear light to vanilla's targets
│       └── warp/                         # Frame warp
├── client/shaders/                       # Slang passes and modules, in folders by topic
└── gametest/java/.../gametest/               # SunflowerGameTest, a class per group of scenes & Benchmark
```

### `mixin/` — Vanilla Integration Points

Each lies in the package of the class that it changes, without the leading `net.minecraft` or `com.mojang`: `LevelRendererMixin` is in `mixin/client/renderer/`, `VulkanBackendMixin` in `mixin/renderpearl/backend/vulkan/`. Those with two targets (`CardinalLightingMixin`, `SectionMaterialsHolderMixin`) go by the first, and are named after what they do.

- **Device & backend setup**:
  - `PreferredGraphicsApiMixin` — returns only `VulkanBackend`.
  - `VulkanFeatureSetsMixin` — appends `RayTracingFeatures.SUNFLOWER_RT` to `requiredFeatureSets()` and `RayTracingFeatures.MEMORY_BUDGET` (`VK_EXT_memory_budget`) to `optionalFeatureSets()`.
  - `VulkanInstanceMixin` — creates the instance at Vulkan 1.4 instead of 1.2.
  - `VulkanBackendMixin` — rejects devices without Vulkan 1.4 where vanilla rejects those without 1.2, and adds `VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT` (and `VMA_ALLOCATOR_CREATE_EXT_MEMORY_BUDGET_BIT` when supported) to `vmaCreateAllocator`.
  - `VulkanConstMixin` — adds `STORAGE_BUFFER | SHADER_DEVICE_ADDRESS | ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY` whenever vanilla creates a `VERTEX` buffer.
  - `FrontendGpuDeviceAccessor` — exposes the underlying `VulkanDevice`.
- **Scene capture & meshing**:
  - `RenderSectionMixin` / `SectionRenderDispatcherMixin` — notify `SectionBlasManager` when section meshes are uploaded, replaced, or released, and `LightGrid` when a section may have changed.
  - `LevelExtractorMixin` — invokes `SectionCompileScheduler` after vanilla schedules visible sections so off-screen sections compile too, tags each entity render state with its entity id (`EntityRenderStateMixin` / `DynamicEntityTag`), and extracts shadow-only entities that vanilla culls.
  - `SectionCompilerMixin` — disables vanilla AO while ray tracing is enabled and takes a `SectionMaterialRecorder` along through each section, see [Materials](#materials). It only watches calls, because Fabric's renderer API redirects them.
  - `CardinalLightingMixin` — sets cardinal lighting to `1.0`.
  - `SectionMaterialsHolderMixin` / `CompiledSectionMeshMixin` — let a section's materials travel with its vertices.
  - `BufferBuilderAccessor`, `TextureBindingAccessor`, `BlockEntityRenderStateAccessor` — open up the vertices of a section and what `DynamicMaterials` needs to know about textures and block entities.
  - `ClientPacketListenerMixin` — hands explosions to `EntityLights`.
  - `LevelRendererMixin` — swaps the collector of `submitFeatures` for a `DynamicCaptureCollector` and marks where each entity and block entity begins and ends.
  - `RenderTypeAccessor`, `RenderSetupAccessor`, `FlameFeatureRendererInvoker`, `LeashFeatureRendererInvoker` — open up what `DynamicMaterials` and the collector need to know about vanilla's feature rendering.
- **Render bypass, UI & camera**:
  - `LevelRendererMixin` — skips vanilla sky, terrain, clouds, and weather draws while `SunflowerRenderer.isActive()`, and the block outline if a style replaces it.
  - `GameRendererMixin` — captures the active projection matrix (including view bobbing and FOV) for ray generation and reverse-Z depth reconstruction, and submits the player's [hands](#hands) to the scene.
  - `CameraMixin` — widens the frustum that vanilla culls by, for the margin and lead of the frame warp.
  - `VulkanCommandEncoderMixin`, `VulkanTransientMemoryMixin` — submit what vanilla's encoder has recorded so far in the middle of a frame, see [Frame Warp](#frame-warp).
  - `MouseHandlerAccessor` — opens up the mouse movement that vanilla hasn't applied yet.
  - `VideoSettingsScreenMixin` — adds a "Sunflower Settings..." button at the top of vanilla's Video Settings screen.
  - `DebugEntrySystemSpecsMixin` — appends VRAM, BLAS compaction, and RT buffer telemetry directly under the GPU driver line in F3 (`DebugEntrySystemSpecs`).

### `config/` — Settings & Persistence

- `SunflowerConfig` — YACL `ConfigClassHandler` writing commented JSON5 to `config/sunflower.json5`.
- `SunflowerConfigScreen` — YACL settings screen with all 55 options, most of which apply at once.
- `DebugView` — which internal image to show instead of the finished frame, mirrored by `DebugView` in `frame.slang`.
- `SelectionOutlineStyle` — how the outline of the targeted block looks.
- `SunflowerModMenu` — optional `ModMenuApi` entrypoint (`compileOnly` dependency).

### `vulkan/` — Vulkan 1.4 Layer

- `SunflowerVulkanContext` — wraps vanilla's `VulkanDevice`, queries `VkPhysicalDeviceAccelerationStructurePropertiesKHR` (scratch alignment), loads compiled SPIR-V (checking `-Dsunflower.shaderDir` before classpath for `F10` reload), creates descriptor set and pipeline layouts, executes transient command buffers, and routes deferred destruction through `VulkanCommandEncoder.queueForDestroy`.
- `RayTracingFeatures` — the device extensions and features the game can't start without, and the optional memory budget.
- `Barriers` — the memory barriers within a frame, each named after the work it keeps apart.
- `EarlySubmit` — submits the frame so far and waits for it with a timeline semaphore of its own.
- `SunflowerBuffer`, `SunflowerImage`, `AccelerationStructure`, `AccelerationScratchBuffer` — VMA-backed GPU resources (`AutoCloseable`, deferred destruction).
- `BlasBatch` — collects BLAS builds and refits with their scratch memory to record them in one call, for terrain, foliage, and dynamic geometry.
- `Std140Writer` — writes uniform buffers one member after the other, aligned as Slang has them.
- `ComputePipeline` — a compute shader with two descriptor sets. Set 0 is shared between pipelines, set 1 is each one's own.
- `DescriptorSets` — `FRAMES_IN_FLIGHT` (`2`) sets from a pool, with partially bound arrays. Only set 0 uses them.
- `PassDescriptors` — the images and buffers that only one pipeline uses, pushed into the command buffer at each dispatch or draw.
- `ShaderCode` — SPIR-V while pipelines are created from it, without a shader module.
- `AddressComputePipeline` — a compute shader that gets all its buffers as addresses in push constants (`waving_update_pass.slang`).
- `GraphicsPipeline` — draws triangles that the shader makes up into vanilla's main target, for `DepthCopyPass` and `SelectionOutlinePass`.
- `GpuProfiler` — timestamps between passes with `-Psunflower.profile`, otherwise does nothing.

### `nrd/` — NVIDIA Real-time Denoisers

Knows NRD and Vulkan, but nothing about the renderer.

- `NrdLibrary` — loads `libNRD.so` from `-Dsunflower.nrdLib` or `SUNFLOWER_NRD_LIB` and calls its C functions. Checks version, encodings, and register spaces against those of `nix/nrd.nix`. Without the library, the renderer logs an error and shows the noisy light.
- `NrdInstance` — one denoiser: which pipelines and images it needs, and which dispatches a frame takes.
- `NrdDenoiser` — creates those pipelines and images, and records the dispatches.
- `NrdFrame`, `NrdRelaxSettings`, `NrdSigmaSettings` — write NRD's `CommonSettings`, `RelaxSettings`, and `SigmaSettings` byte by byte. `NrdSettings` stands for the settings of any denoiser.
- `NrdMethod`, `NrdResource` — NRD's numbers for the denoisers and images in use.

### `scene/` — Geometry & Acceleration Structures

- `SectionGeometry` — extracts per-layer vertex buffer device addresses and offsets directly from vanilla's `CompiledSectionMesh` (`DefaultVertexFormat.BLOCK`, 28 bytes/vertex: `float3 pos`, `RGBA8 tint`, `float2 uv`, `2×int16 light`, whose upper bytes hold what `vertex_light_word.slang` describes).
- `QuadIndexBuffer` — shared GPU index buffer (`0, 1, 2, 2, 3, 0` per quad) reused by every terrain BLAS build.
- `SectionBlasManager` & `BlasCompactor` — consumes mesh upload/release events from a lock-free `ConcurrentLinkedQueue`, builds up to two BLASes per section (opaque: `SOLID` + `CUTOUT`; translucent: `TRANSLUCENT`) with `ALLOW_COMPACTION`, queries compacted sizes into per-batch query pools, polls non-blockingly on later frames, and records compacting copies (`VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR`) before replacing the originals via deferred destruction.
- `TlasBuilder` — double-buffered (`FRAMES_IN_FLIGHT = 2`) camera-relative TLAS and `GeometryRecord` storage buffer (`64` bytes/record: addresses of the vertices and of their previous positions, origin, first vertex, layer, texture, `GeometryFlags`, and either a `SurfaceMaterial` or the address of one per quad). Uses instance mask `1` for opaque, `2` for translucent, `4` for shadow-only, `8` for what shades foliage, and `16` and `32` for the player's hands and what is see-through in them; camera rays use `1 | 2 | 16 | 32`, shadow rays `1 | 4`, and sun shadow rays from foliage `8`. Sections whose foliage waves are there twice: their refitted BLAS with mask `1`, and the resting one with mask `8`.
- `SectionMaterialRecorder`, `SectionMaterials`, `OverlayMesher`, `FoliageMesher`, `TranslucentMaterials`, `SectionMaterialBuffer`, `MaterialClassifier`, `SurfaceMaterial` — see [Materials](#materials).
- `FoliageClassifier`, `FoliageType` — which blocks are foliage, how they take light, and how they wave.
- `WavingFoliage`, `FoliageWind` — every frame, copies the foliage within 48 blocks out of vanilla's vertex buffers with `waving_update_pass.slang`, moved by the wind, and refits a BLAS per section around it. Up to 262,144 quads; whatever is further away keeps its resting BLAS. A quad is not flat once the wind has moved its corners, so `FoliageMesher` lets quads with the same corners split along the same diagonal. Otherwise the two sides of a plant come apart in the middle and rays from one hit the other.
- `EntityLights` — the lights of burning and glowing entities, items on the ground and in hands, and explosions.
- `BlockEmitters` — color, range, position, and size of the light of each block state, and the color of its glow in the air.
- `LightGrid`, `LightGridBuilder` — see [Emissive Lights](#emissive-lights). The buffer's layout is mirrored in `light_grid.slang`.
- `TextureTable` — the frame's textures for the bindless `textures[]` array, refilled every frame because vanilla may recreate any of them.
- `DynamicScene` — owns the capture. Groups vertices into objects keyed by entity id or block position and works out their previous positions: copied from last frame where the vertex count is unchanged, otherwise moved rigidly with the object.
- `DynamicCaptureCollector` — a `SubmitNodeCollector` that turns submissions into triangles right away and forwards text, outlines, cracks, and gizmos to vanilla's collector. Overrides Fabric's mesh variants too, which all block models take. Layers that vanilla draws over each other in one plane are lifted 0.5 mm apart.
- `DynamicMaterials` / `DynamicMaterial` — translate a `RenderType` or particle layer into texture slot, layer, and `FLAG_*` bits (`GeometryFlags`).
- `DynamicVertexConsumer` / `DynamicMesh` — assemble quads, strips, and fans into an unindexed triangle list (`32` bytes/vertex: the 28 terrain bytes plus a `snorm8x4` normal), relative to the camera.
- `DynamicBlasBuilder` — per frame in flight, uploads the mesh sorted into `(mask, texture, layer, flags)` buckets and builds one BLAS per mask with `PREFER_FAST_BUILD`, one geometry per bucket. Unlit geometry lives under the translucent mask so that it casts no shadow. Dynamic instances disable facing culling; the shader culls one-sided candidates by flag.
- `SectionCompileScheduler` — walks chunk columns around the camera nearest-first (radius capped at 16, budgeted at 32 sections/frame and 128 total queued) to compile dirty off-screen sections.

### `render/` — Frame & Passes

- `SunflowerRenderer` — records the frame in order and owns everything that lives as long as the client.
- `FrameTargets` — the images described under [G-Buffer](#g-buffer).
- `Atmosphere` — the parts of `Frame` about the sky and the air: dimension, sun and light direction, weather, moon phase, biome, the medium around the camera, End flashes, and blindness. Uses `SmoothedValue` for values that follow their target gradually and `LightshaftSense` for how strong the lightshafts are. `resetHistory`, a new world, and teleports over 32 blocks make all of it jump.
- `FrameUniforms` — the `Frame` uniform buffer (640 bytes) and the previous frame's view. Settings and states that are on or off share one word, whose bits are `Feature` in `frame.slang`. Returns a `FrameView` with what the CPU side of later passes needs.
- `CameraView` — one frame's camera: matrices, eye, and forward axis for the shaders, and the view and projection apart for NRD.
- `SceneEffects` — the uniform buffer for portals, the enchantment glint, and the lights of entities (64 bytes and 32 for each of 31 lights).
- `WeatherColumns` — where rain and snow fall around the camera, as vanilla has worked it out, for `weather.slang`.
- `NoiseTexture` — Complementary's noise and wave images with a repeating, linear sampler. The CPU writes them straight into the image.
- `SceneBindings` — descriptor set 0, written once per frame for all passes. In order: `Frame`, TLAS, geometry records, textures, light grid, noise, waves, `REFRACTION`, `SceneEffects`, `SkyPalette`, and the entries and samples of the radiance cache.
- `RadianceCache` — the buffers of the [radiance cache](#radiance-cache), and the pass that brings it up to date.
- `ScreenPass` — a shader that looks along the camera ray of every pixel. `ScreenPass.Shader` lists all twelve with the images they read, also from last frame, and write, in the order of their bindings.
- `FrameDenoisers` — RELAX and SIGMA, see [Denoising](#denoising) and [Soft Sun Shadows](#soft-sun-shadows). Each has its own history, and only exists while its setting is on.
- `TemporalAntiAliasingPass` — see [Temporal Anti-Aliasing](#temporal-anti-aliasing).
- `CompositePass` — lights the scene, and also needs the denoised light, the previous frame's light, and the weather.
- `PostProcessPass` — see [Post-Processing](#post-processing).
- `FrameWarp`, `LateLatch`, `TurnPredictor`, `CameraTurn`, `FrameWarpPass` — see [Frame Warp](#frame-warp). `TracedPicture` is a finished picture with its depth and the view it was seen from.
- `SelectionOutlinePass` — draws the outline of the targeted block in the styles that vanilla's lines can't show.
- `DepthCopyPass` — single fullscreen triangle graphics pass (`depth_copy_pass.slang`) that copies traced `R32_SFLOAT` depth into vanilla's reverse-Z `D32_SFLOAT` main depth attachment (which lacks storage-image usage).
- `RenderPasses` — all pipelines of one shader generation; `F10` replaces them together or not at all.
- `RendererStats` — the F3 lines.

### `shaders/` — Slang Pipeline

`build.gradle` compiles every `.slang` file containing a `[shader("compute"|"vertex"|"fragment")]` attribute into `build/generated/shaders/assets/sunflower/shaders/*.spv` (SPIR-V 1.5, column-major matrices, `spvRayQueryKHR` + `sm_5_1` for non-uniform indexing, `-O2`).

Passes (compute, `8×8` workgroups unless noted):

- `waving_update_pass.slang` — moves the foliage near the camera in the wind. Whatever looks up the block that a surface belongs to, like the noise of `addRelief`, needs its resting position (`loadResting`), as leaves bend across the border to the next block.
- `sky_palette_pass.slang` — works out the colors of this moment, see [Sky](#sky). A single thread.
- `gbuffer_pass.slang` — traces the camera ray, refracts it at water, and writes the G-buffer.
- `sun_shadow_pass.slang` — rebuilds each lit surface's position from `viewZ` and traces one shadow ray to a point of the light's disc, tinted by water and glass, see [Soft Sun Shadows](#soft-sun-shadows). Rays from foliage start at its resting position and only meet resting foliage (`foliageSunOrigin`), so that shadows on it move along with it. Everything else is shaded by foliage as the wind moves it.
- `translucency_pass.slang` — see [Translucency](#translucency).
- `restir_di_temporal_pass.slang`, `restir_di_spatial_pass.slang` — pick an emitter for each surface and light it, see [Emissive Lights](#emissive-lights).
- `light_change_pass.slang`, `light_confidence_pass.slang` — find out where that light has changed, see [Light Changes](#light-changes).
- `gi_diffuse_pass.slang`, `gi_specular_pass.slang` — see [Indirect Light](#indirect-light).
- `restir_gi_spatial_pass.slang` — see [ReSTIR GI](#restir-gi).
- `radiance_cache_update_pass.slang`, `radiance_cache_resolve_pass.slang` — see [Radiance Cache](#radiance-cache).
- `translucent_light_pass.slang` — finds light on water and glass for the same cache, see [Translucency](#translucency).
- `air_reach_pass.slang`, `air_light_pass.slang` — find the light in the air before the camera, and `volumetric_pass.slang` marches through that at half resolution, see [Fog and Volumetrics](#fog-and-volumetrics).
- `camera_clouds_pass.slang` — marches through the clouds before each pixel and averages that over time, see [Clouds](#clouds). Traces nothing.
- `composite_pass.slang` — lights the G-buffer, puts everything in the air and all translucent surfaces over it, and draws the debug views. Traces nothing.
- `taa_pass.slang` — see [Temporal Anti-Aliasing](#temporal-anti-aliasing).
- `eye_adaptation_pass.slang`, `bloom_extract_pass.slang`, `bloom_downsample_pass.slang`, `bloom_blur_pass.slang`, `post_grade_pass.slang`, `fxaa_pass.slang`, `post_final_pass.slang` — see [Post-Processing](#post-processing).
- `frame_warp_pass.slang` — turns the finished picture, see [Frame Warp](#frame-warp).

Graphics: `depth_copy_pass.slang` writes reverse-Z `SV_Depth`, `selection_outline_pass.slang` draws the block outline.

A shader with an entry point ends in `_pass`, and Java names it by its path without the extension (`"lighting/sun/sun_shadow_pass"`). Everything else is a module, which others import by its path (`import lighting.emissive.light_grid;`). Always use the whole path, even from the same folder, so that each module has only one name:

| Folder | Modules besides the passes |
| --- | --- |
| `common/` | `frame` (uniforms, camera rays, encodings of the G-buffer), `gbuffer_surface` (reads the G-buffer back into a `VisibleSurface`), `scene_effects`, `math`, `color`, `noise` (low-discrepancy and random numbers), `noise_texture` |
| `geometry/` | `ray_traversal` (scene bindings, texture sampling, and `traverse`, the only loop over ray hits), `terrain` (decodes vertices into a `Surface`), `vertex_light_word`, `anisotropic` |
| `material/` | `surface_material`, `hit_material`, `material_response`, `celestial_highlight`, `brdf`, `wet_puddles`, `portals`, `entity_effects`; `ipbr/` with `ipbr` and its parts |
| `translucency/` | `translucent_rays` (rays that go on through water and glass), `translucent_light` (what they make of light from either side), `view_path` (a camera ray's way through them), `water_glass` |
| `foliage/` | `foliage`, `waving` |
| `lighting/` | `surface_lighting` (vanilla's light levels, direct light, the Nether's haze), `direct_light` |
| `lighting/emissive/` | `light_grid`, `light_candidates`, `di_reservoir` |
| `lighting/indirect/` | `gi_bounce` (light from where a ray ends), `gi_reservoir` |
| `lighting/radiance_cache/` | `radiance_cache`, `light_path` (what a ray finds, and leaves there) |
| `lighting/sun/` | `sun_visibility` (how the sun's shadow is stored, with and without SIGMA) |
| `sky/` | `sky`, `atmosphere` (`SkyPalette`), `celestial`, `night_sky`, `clouds`, `cloud_history` (what the clouds pass leaves behind) |
| `air/` | `fog`, `air_layer`, `weather`, `dimension_volumes` |
| `post/` | `post_scene`, `post_settings`; `bloom/` with `bloom_fog`, `bloom_tiles`, `bloom_upsample`, `distant_light_bokeh` |

Each tracing shader declares a single `RayQuery<RAY_FLAG_NONE>` and passes it to everything that traces. What a ray does with the surfaces on its way is up to an `IHitFilter`, so a new kind of ray needs a new filter instead of a new loop.

Filters test opaque surfaces for holes with `SceneHit.isSolid`, which only reads texture coordinates and the vertex alpha (`CutoutPoint`), and the corners' positions if the ray has a width. It has to agree with `sampleSurface`, so camera rays take all their anisotropic taps here too: with a single one, 2–3 % of the pixels over a forest change and distant grass gets thinner.

Structs with members that aren't public need an explicit `__init()`: in other modules, Slang leaves those members undefined for `{}` and doesn't warn.

## RenderPearl Vulkan Invariants

1. **Vulkan 1.4 through separate feature structs**: Vanilla is written for Vulkan 1.2 and chains a struct for each newer feature it needs (`synchronization2`, `dynamicRendering`, `vertexAttributeInstanceRateDivisor`). `VkPhysicalDeviceVulkan13Features` and `VkPhysicalDeviceVulkan14Features` contain the same features and may not be chained next to them, so `RayTracingFeatures` uses `VkPhysicalDeviceMaintenance5Features` and `VkPhysicalDeviceHostImageCopyFeatures`. `VulkanPNextStruct` adds each struct only once. Push descriptors have no struct of their own and are enabled by `VK_KHR_push_descriptor`, which vanilla requires.
   - Of these, only `hostImageCopy` is optional in Vulkan 1.4. Ray tracing GPUs have it on current drivers.
   - Compute shaders leave the subgroup size to the driver. RADV already runs those with ray queries as Wave32: asking for it changed nothing on an RX 9060 XT, slowed down the composite pass, and Wave64 was slower for everything that traces.
2. **Layouts**: Vanilla keeps its textures in `VK_IMAGE_LAYOUT_GENERAL`. Sunflower images are transitioned to `GENERAL` on creation and stay there.
3. **Target orientation & depth**: Vanilla's main color target (`R8G8B8A8_UNORM`) is stored bottom-up (row 0 = bottom); main depth (`D32_SFLOAT`) is reverse-Z (`0.0` at far/sky, `1.0` at near).
4. **Frames in flight**: `SunflowerVulkanContext.FRAMES_IN_FLIGHT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT` (`2`). Per-frame uniforms, TLAS slots, dynamic geometry and BLASes, and descriptor set 0 are double-buffered.
5. **Panoramic mode**: `SunflowerRenderer.isActive()` yields to vanilla during panoramic screenshots so six views in one submission do not overwrite the same frame buffers.

## Planned Direction

Sunflower is intentionally growing in small, visually verified milestones:

1. **Foundation + raw RT sun shadows + BLAS compaction & F3 telemetry** *(done)*
2. **Dynamic geometry** — entities, block entities, particles, and player shadows, with previous positions *(done)*.
3. **G-buffer & motion vectors** — multi-pass G-buffer, camera/entity motion vectors, and debug views *(done)*.
4. **Emissive lights, indirect light & reflections** — light grid, ReSTIR DI, and diffuse and reflected light *(done)*.
5. **Visuals & materials** — atmosphere, clouds, night sky and weather, water and glass, Integrated PBR+ materials and puddles, foliage and wind, portals and entity effects, post-processing *(done, see [visual-todo.md](visual-todo.md))*.
6. **Performance optimization** *(TBD, see [visual-todo.md](visual-todo.md))* — Hi-Z SSRT before BVH fallback. Volumetrics have a temporal 3D grid, `gi_diffuse`/`gi_specular` are split, clouds are temporal, rays end in a world-space radiance cache, and ReSTIR GI shares them between pixels and frames *(done)*.
7. **Denoising, upscaling & frame generation** — NVIDIA NRD for diffuse light, reflections, and soft sun shadows, TAA and FXAA *(done)*; upscaling and frame generation *(deferred)*.
