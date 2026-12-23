# Architecture

Sunflower is a Java 25, Vulkan 1.4 + Slang ray-traced renderer built directly on Minecraft 26.3's native Vulkan backend (`com.mojang.renderpearl.backend.vulkan`). It replaces vanilla world rendering with compute ray queries while keeping vanilla's terrain meshing, texture atlases, overlays, and HUD.

## Frame Flow

```mermaid
flowchart TD
    A["Mesh workers, with SectionMaterialRecorder (materials, overlays, foliage, kinds of glass)"] --> B["TerrainStaging uploads to vanilla’s UberGpuBuffer"]
    B --> C["SectionBlasManager (builds queued BLASes)"]
    B --> L["LightGrid (emissive blocks, grid built in the background)"]
    X["LevelExtractorMixin (tags entities, adds unseen shadow casters)"] --> Y["DynamicCaptureCollector in submitFeatures"]
    Y --> Z["DynamicScene (vertices, previous positions, BLASes)"]
    C --> W["waving_update_pass.slang + WavingFoliage (moves and refits foliage near the camera)"]
    W --> F["TlasBuilder (camera-relative TLAS + GeometryRecords)"]
    Z --> F
    VX["Voxy WorldEngine (optional, worker thread)"] --> T["DistantTerrain (surface tiles with section handoff)"]
    T --> F
    P["FrameUniforms, SceneEffects, WeatherColumns"] --> SP["sky_palette_pass.slang (colors of this moment)"]
    F -. "wireframe" .-> WF["wireframe_pass.slang (visible BLAS triangles and depth)"]
    WF --> H
    F --> G["gbuffer_pass.slang or gbuffer_dry_pass.slang (camera rays, refraction, materials, motion vectors)"]
    SP --> G
    L --> G
    G --> S["sun_shadow_pass.slang (1 tinted shadow ray to the sun's disc)"]
    G --> TR["translucency_pass.slang (up to 8 layers, 3 reflected rays)"]
    G --> T["restir_di_temporal_pass.slang (a light from random ones or last frame, 1 ray)"]
    R["Previous frame's reservoirs"] -.-> T
    T --> U["restir_di_spatial_pass.slang (a light from 2 neighbours, 1 ray)"]
    U --> V["gi_diffuse_pass.slang, or restir_pt_initial_pass.hlsl (1 to 4 rays, and a shadow ray for each where the radiance cache can't tell)"]
    V -. "with ReSTIR PT" .-> VR["restir_pt_temporal_pass.hlsl, restir_pt_spatial_pass.hlsl (a path of last frame's or of a neighbour's, 2 rays)"]
    U --> VS["gi_specular_pass.slang (1 reflected ray and up to 3 more where the cache can't tell, glossy surfaces only, and with ReSTIR PT only smooth ones)"]
    PC["Previous frame's radiance cache"] -.-> V
    PC -.-> VS
    PC -.-> TR
    D --> RU["radiance_cache_update_pass.slang (a path from one pixel of each block)"]
    SD --> RU
    RU --> RS["radiance_cache_resolve_pass.slang (NVIDIA's SHaRC, light by place, for the next frame)"]
    G --> TL["translucent_light_pass.slang (lamps and bounced light on water and glass, a layer of one pixel of each block)"]
    TL --> RS
    D --> TR
    SD --> TR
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
    AA --> PP["PostProcessPass (eye adaptation, bloom, exposure, FXAA in FP16)"]
    K -. "debug view" .-> H
    PP --> FW["FrameWarp (waits for the GPU, reads the mouse) + frame_warp_pass.slang (turns the picture, cuts off the margin)"]
    FW --> OUT["HdrOutput (crop, sharpen, tone map, grade, vignette)"]
    OUT --> H["HdrOutput.show (color and reverse-Z depth) + SelectionOutlinePass"]
    H --> I["Vanilla draws text, outlines, breaking, gizmos"]
    RS --> HL["HandLayerPass.recordLight (light at the camera)"]
    F --> HL
    HL --> HP["HandLayerPass.record (hand_pass.slang and hand_glow_pass.slang)"]
    PP -. "exposure" .-> HP
    I --> HO["HandLayerPass.draw at vanilla's render3dHud: hand_overlay_pass.slang (hands and their glow over the world)"]
    HP --> HO
    HO --> J["Vanilla draws text on held maps, effects before the eyes, HUD"]
```

Everything inside `SunflowerRenderer.render()` runs in a single transient command buffer (`SunflowerVulkanContext.runTransient`), or in two with the [frame warp](#frame-warp). They are recorded right after vanilla clears its main render target and before any render pass opens. `Barriers` has a synchronization2 barrier for each kind of transition on the way, which waits for and flushes only what the next step needs: displaced foliage to BLAS builds, BLAS builds to size queries and the TLAS, uploaded distant vertices to their builds, the scene to ray tracing, compute pass to compute pass, the finished picture to the copy and draws into vanilla's targets, and those to the block outline. Only the end of the command buffer has a full barrier, as vanilla may do anything next and the next frame reuses scratch memory, foliage, and the sky palette. `SunflowerRenderer.endWorld` records one more command buffer at vanilla's `render3dHud`, between two full barriers, for the world picture of [frame generation](#frame-generation) and the [hands](#hands) on top. The hand light, history tolerance, sun shadow, translucent light, air reach and first ReSTIR passes can run together. Diffuse light, reflections, light in the air and camera clouds follow, then light change and light confidence. SIGMA and the light denoiser each have their own barriers and timing. Translucency comes after them, as water and glass reflect the smooth light of what is in the picture. Volumetrics and the radiance cache update can run together after that. A noisy light view skips both denoisers. The next denoised frame starts their histories over.

### G-Buffer

`FrameTargets` owns the images between the passes and the reservoirs. They are as large as the traced picture, which is the screen plus the margin of the [frame warp](#frame-warp), except for the volumetrics with half its width and height, rounded up (`Target.divisor`), and the light in the air, a volume of one texel per 8×8 pixels and 64 slices (`Target.depth`). `Frame.size` is that of the traced picture, and `Frame.pictureSize` that of the finished one, which only differ with [upscaling](#upscaling). A `ScreenPass` runs once per texel of its outputs, or per block of them (`Shader.blockSize`). All images have `STORAGE | SAMPLED` usage, stay in `VK_IMAGE_LAYOUT_GENERAL`, and are recreated together on a resize. `Target.isNeeded` says which of them a frame uses, and `Target.isKept` which the next one reads again, both from the `FrameView`. What isn't needed shrinks to one texel, as some shaders still have a binding for it. What is kept exists twice, and `FrameTargets.beginFrame` swaps the two. The composite pass writes the scene's light into `EMISSIVE_DIFFUSE`, whose last reader it is. Only the debug views of ReSTIR and of motion reprojection have an image of its own for that. Disabling tracing releases these images and NRD pools through deferred destruction while preserving denoiser pipelines.

| Image | Format | Contents |
| --- | --- | --- |
| `ALBEDO` | `R8G8B8A8_UNORM` | sRGB texture × tint; alpha is the kind of surface (`KIND_*` in `frame.slang`) |
| `NORMAL_ROUGHNESS` | `R16G16B16A16_SFLOAT` | world-space shading normal (geometric on plants), linear roughness (`0` in the sky) |
| `VIEW_Z` | `R32_SFLOAT` | linear view depth, negative in front of the camera, `-1e6` in the sky |
| `MOTION_VECTORS` | `R16G16B16A16_SFLOAT` | previous − current UV, previous − current view depth, `1` on dynamic geometry or the kind of foliage (`encodeFoliage`) |
| `PICTURE_MOTION` | `R16G16B16A16_SFLOAT` | previous − current UV of the layer that shows most, its view depth for TAA and its dynamic marker |
| `SURFACE_META` | `R8G8B8A8_UNORM` | octahedral geometric normal (shading on plants), sky light, block light |
| `REFRACTION` | `R32G32_UINT` | two half floats for the offset in the view plane or the octahedral sky direction, and a full float for the distance to water (`0` without any), see `refraction.slang` |
| `TRANSLUCENT_ADD` | `R16G16B16A16_SFLOAT` | light of all translucent surfaces, gamma-encoded, and the distance to the nearest (`0` without one). Before this pass the alpha is zero for no layers, positive for a layer search or negative for a single water hit. |
| `TRANSLUCENT_MUL` | `R8_UNORM` | what they leave of the picture and of the light in the air behind them |
| `EMISSION` | `B10G11R11_UFLOAT_PACK32` | light that the surface gives off, linear |
| `MATERIAL` | `R8G8_UNORM` | metalness and reflectance (`Gloss` in `brdf.slang`) |
| `SUN_SHADOW` | `R8G8B8A8_UNORM` | whether nothing solid is in the way of the light from `Frame.lightDirection`, and how much of it arrives per color, through water, glass, and clouds, also above 1 in caustics (`sun_visibility.slang`) |
| `SUN_PENUMBRA` | `R16_SFLOAT` | how wide the shadow's edge is in blocks, for [SIGMA](#soft-sun-shadows) |
| `EMISSIVE_DIFFUSE` | `R16G16B16A16_SFLOAT` | diffuse light straight from emitters before the surface's color, distance to the emitter |
| `DIFFUSE_DIRECTION` | `R16G16B16A16_SFLOAT` | where diffuse light comes from on average, times its brightness, only with `smoothRelief`, see [Denoising](#denoising) |
| `LIGHT_SAMPLE` | `R32G32B32A32_UINT`, 1/3 size, kept for a frame | which emitter lit one pixel of every 3×3, and how much (`LightSample` in `light_sample.slang`), see [Light Changes](#light-changes) |
| `LIGHT_CHANGE` | `R16G16_SFLOAT`, 1/3 size | how much of that light has come or gone since the previous frame, and how much light there is or was |
| `LIGHT_CONFIDENCE` | `R8_UNORM`, 1/12 size, kept for a frame | how much of the past the denoiser and the reservoirs may keep |
| `HISTORY_TOLERANCE` | `R8_UNORM` | where the denoiser may keep the past of another surface than the one in the pixel now, see [Denoising](#denoising) |
| `DIFFUSE`, `SPECULAR` | `R16G16B16A16_SFLOAT` | noisy light and hit distance in blocks for the [denoiser](#denoising) |
| `VOLUMETRICS` | `R16G16B16A16_SFLOAT`, half size | lightshafts or the End's beams, linear, and `1`; in the Nether the storm's gamma-encoded color × opacity, and what it lets through; each texel belongs to the pixel at its corner |
| `LIGHT_FOG` | `B10G11R11_UFLOAT_PACK32`, half size | the glow around emissive blocks, as the square of how bright it looks |
| `AIR_REACH` | `R32_SFLOAT`, 1/8 size | how far each column of the [grid of the air](#the-grid-of-the-air) can be seen |
| `AIR_SUNLIGHT` × 2 | `R16G16B16A16_SFLOAT`, 1/8 size, 64 deep | sun, moon or End light per cell times the number of frames in its average, and that number, which is 0 in cells that nobody sees; in turns |
| `AIR_GLOW` × 2 | `R16G16B16A16_SFLOAT`, 1/8 size, 64 deep | light of emissive blocks in each cell, to the fourth power of how bright it looks, as noise has to be averaged before the root, and `1`, or `0` in cells that nobody sees; in turns |
| `CLOUDS` × 2 | `R16G16B16A16_SFLOAT` | the clouds before everything else: their light, gamma-encoded and without the aurora's glow and blindness, and what they let through; the two take turns |
| `CLOUD_RECORD` × 2 | `R32_UINT` | distance to the first of these clouds, how many marches they are the average of, and how much of them a surface hides (`CloudRecord` in `cloud_history.slang`); in turns too |
| `ANTI_ALIASED` × 2 with TAA | `R16G16B16A16_SFLOAT` | the scene's linear light after [TAA](#temporal-anti-aliasing), and how many frames it is made of; in turns |
| `DEPTH` × 2 with warp, otherwise × 1 | `R32_SFLOAT` | reverse-Z depth for `HdrOutput.show` and the previous frame for warp edge filling |
| `DEBUG` | `R8G8B8A8_UNORM` | the active debug view, shown instead of the finished picture |
| `SCENE_LIGHT` × 2 for two debug views | `R16G16B16A16_SFLOAT` | the scene's linear light, which `EMISSIVE_DIFFUSE` holds otherwise (`FrameTargets.sceneLight`); in turns |
| `SURFACE_POINT` × 2 | `R32G32B32A32_UINT` | where each lit surface is, its normal, roughness and kind of foliage (`surface_point.slang`), `0` without one; in turns |
| reservoirs of ReSTIR DI | buffer, 2 × 24 bytes per pixel | each pixel's emitter, its weight and how many frames it counts for: found in this frame, and kept for the next (`rtxdi_reservoirs.slang`) |
| reservoirs of ReSTIR PT | buffer, 2 × 64 bytes per pixel | the same for paths: where one goes, the random numbers that lead it there, and the light that it finds |

Refraction is there for water waves, the penumbra for soft sun shadows, and each indirect light for the frames that trace it. Emissive lighting needs the light samples, and only its denoising the images of light changes. The history tolerance is for denoised light. The glow volume belongs to colored light fog.

### Materials

Vanilla's vertices don't say which block they belong to, and its textures hold nothing but colors. After each fluid or model emits its quads, `SectionMaterialRecorder` reads each builder's count once. The previous material counts give the start of those same ranges for `OverlayMesher` and `FoliageMesher`. A completely culled model needs no classification. `TranslucentMaterials` keeps the block and the emitting call for each range. It reads winding for water and face axes for glass, and shares each plane's neighbour mask across a block's faces.

| What | Where it goes | Written by → read by |
| --- | --- | --- |
| the `SurfaceMaterial` of each quad | the worker holds one material until a second appears and checks the ranges it splits for wind. A uniform range takes one ID in the geometry record. Mixed ranges copy straight to the staging buffer at 16 bits per quad | `SectionMaterials` → `loadMaterial` in `terrain.slang` |
| how foliage takes light and waves | bits of the light word that vanilla leaves at 0 | `FoliageMesher` → `LightWord` |
| water, kinds of glass, ice, and which neighbours are the same glass | the same bits of translucent quads | `TranslucentMaterials` with `TranslucentBlock` → `LightWord` |

- **Overlays**: Vanilla draws the tinted grass on the sides of a grass block (cutout layer) as a second quad in the same place as the dirt (solid layer), and the later one wins. Both are equally far along a ray, so which one it met used to be up to the BVH. `OverlayMesher` compares the cutout quads of each block with those that the block added before, in both layers, and lifts any that has the same four corners and faces the same way by half a millimetre. The two sides of a plant share their corners too, but face away from each other and stay. Blocks that move and items are lifted by `DynamicScene` in the same way.
- `SurfaceMaterial` is a dense enum that exists twice, in `surface_material.slang` and `SurfaceMaterial.java`. The Gradle task `checkMaterials` fails the build if they differ. Its groups (`isBlock()`, entities, items) are ranges, so the order matters.
- `MaterialClassifier` reads `materials/{block,entity,item}.properties`, which list the names in the game for each `SurfaceMaterial`. Everything else is `Unknown` and looks matte.
- `ipbr.slang` turns a `SurfaceMaterial` and the color of a texel into smoothness, metalness, reflectance and emission. `relief.slang` turns the normal as if bright texels stood out. The functions for each group of materials are in `ipbr_ground`, `ipbr_plants`, `ipbr_metals`, `ipbr_crafted`, and `ipbr_entities`, which implement the same module. The material constants come from Complementary Shaders’ Integrated PBR+.
- `ShadedHit` in `hit_material.slang` is what any ray makes of a hit, with entity effects and foliage, for the G-buffer, indirect light, and reflections in water alike.
- **Gloss** (`brdf.slang`) is that of glTF's metallic-roughness model: GGX with a linear roughness, `0.16 × reflectance²` straight on for everything but metals, and a metal's own color for those. What the highlight reflects is missing from the diffuse light.
- **Textures** (`texture_filter.slang`): a ray knows the footprint that it has on a surface, from ray differentials for the camera and as a cone for all others. `sampleFiltered` hands it to the sampler as gradients, which picks the mip level and takes the anisotropic samples. Up close the texels stay squares with edges as wide as a pixel, as vanilla's terrain shader draws them. No sample leaves the sprite.

### History

- **Jitter** (`Frame.jitter`) only moves the camera rays (`cameraRay`). Matrices and motion vectors know nothing of it, and `steadyDepth` in `gbuffer_pass.slang` gives vanilla the depth in the middle of each pixel, as its overlays would flicker otherwise. There is none without TAA or with a debug view.
- What still holds of the last frame is told by `Frame.kept` (`Kept` in `frame.slang`), as `Feature` has only one bit left.
- UV `(0, 0)` is the corner of pixel `(0, 0)`, which is at the bottom left. `prevUV = uv + motion.xy`.
- Previous positions are relative to the *previous* camera. `FrameUniforms` (previous matrices) and `DynamicScene` (previous vertices) each remember that camera. Both take it from `cameraRenderState.pos` exactly once per traced frame, and only `SunflowerRenderer.resetHistory` clears them, together: on disconnect, a level change (portals), and `F7`. The radiance cache starts over with them.
- The eye and the view axis come out of the projection matrix, so view bobbing, hurt tilt, and nausea are part of the motion vectors and of `viewZ`.
- `FrameView.hasHistory` gates reuse for the whole picture. Anything new in the `PictureSettings` (a resize, a switch of upscaling, of the frame warp or of the debug view), a teleport of 32 blocks or more, a turn of at least 90° in one frame, a change of camera medium or a jump of the sun discards the previous picture for one frame. This applies to TAA, reservoirs, cloud and air histories, light confidence, NRD, eye adaptation, hands, upscaling, generation and warp edge filling. Motion vectors keep their previous coordinate system. Individual passes can also reject history locally.
- Reservoirs are only reused if the previous frame wrote any (`Kept::DiReservoirs`, `Kept::PtReservoirs`), and only where the previous surface is the same one by depth (10 %) and normal (0.5, 0.6 for paths). They count for less where [the light has changed](#light-changes).
- Clouds have a history of their own, see [Clouds](#clouds). It also ends when the altitude of the clouds changes, when someone sets the clock, and with a teleport over 32 blocks. Rain and changes of the sky's color shorten it (`Frame.cloudLightChange`).
- The [radiance cache](#radiance-cache) remembers light by place, so that neither the camera nor a teleport or a resize matters to it. It starts over when someone sets the clock (`FrameView.timeJumped`), or after a frame without it.
- The sky moves as if infinitely far away. What was behind the previous camera points outside of the image.

### Emissive Lights

`LightGrid` looks through a section's blocks whenever vanilla sets its mesh, even to an empty one, at most 1 ms per frame. Sections whose palette has no light-emitting state are done at once. Emitters that fill their whole block, like glowstone and lava, only count if some neighbour lets their light out. When emitters change or the camera has moved 8 blocks, `LightGridBuilder` lays out a new grid on a background thread, which the renderer copies once into device-local memory and shares across in-flight frames. The worker visits each cluster’s cells once and reuses the cell lists, cluster indices, alias tables and output array after the render thread has copied the used words into a staging page. It compares ordered emitter lists after burial checks to ignore unrelated remeshes.

The grid has 32×16×32 cells of 8³ blocks. Emitters are grouped into clusters of 4³ blocks, and a cell with one cluster holds its first emitter and count directly. Each of its emitters is equally likely. Cells with several clusters have an alias table weighted by power over squared distance. Drawing a light therefore takes constant time and knows its exact probability, no matter whether there is one torch or a lake of lava. A hash table finds the emitter of a block, for glow and for lights picked in earlier frames: these are remembered by a key made from the block's world position, which survives a new grid. Block keys use 11 bits each for X and Z and 8 for Y. Bit 30 is reserved for held and entity lights, and bit 31 for RTXDI, whose reservoirs mark with it that they hold a light.

NVIDIA's RTXDI library then shares these lights between frames and pixels (Bitterli et al., "Spatiotemporal reservoir resampling for real-time ray tracing with dynamic direct lighting"):

1. **Temporal pass** (`restir_di_temporal_pass.slang`): draws 8 lights from the grid and 4 of entities (`drawEmitters` in `light_candidates.slang`), keeps one in proportion to the light it would give, and drops it if a shadow ray finds it hidden. RTXDI then picks between that one and last frame's, which counts for one frame. With 20, as in RTXDI's sample, surfaces beside lamps come out darker than without any reuse. Its boiling filter drops lights that count for far more than those of the other 63 pixels of a group.
2. **Spatial pass** (`restir_di_spatial_pass.slang`): RTXDI picks between the pixel's own light and those of 2 neighbours within 32 pixels, a last shadow ray goes to the result, and the surface is lit with it. The next frame starts from that pick, or from none if the ray has found it hidden. One pixel of every 3×3 also keeps it for [Light Changes](#light-changes).

- **What is ours**: `restir_di_bridge.slang` tells RTXDI about surfaces, emitters and what the light of one is worth on the other, and `rtxdi_reservoirs.slang` where its reservoirs are. RTXDI knows emitters by their keys, and last frame's surfaces from `SURFACE_POINT`.
- **No permutation sampling**: RTXDI's sample looks a surface's past up at a neighbour's place. Four times as many lights turned out to be hidden that way, which show as dark specks, and nothing got smoother for it.
- **Pairwise bias correction**: weighs each neighbour against the pixel alone, by how likely either surface was to find the other's light. It takes 0.04 ms more than RTXDI's basic one, and slightly fewer pixels flicker on a walk. 4 neighbours in place of 2 took 0.3 ms more and changed nothing.
- **Hidden lights don't come back**: without that, or with the temporal pass's pick for the next frame, the picture is 2 to 4 PQ steps brighter, but flickers more.

Shadow rays end at the cube that encloses what glows in a block, so lamps don't stand in their own light. The points they go to are spread over a sphere in that cube, which makes the shadows soft. The held light isn't in the grid; it is an extra candidate for every pixel (`HELD_KEY`). Nor are the up to 31 lights of `EntityLights`, which keep their slots for as long as they exist so that reservoirs can refer to them.

The light of a torch comes from within its flame, so texels that glow get no light of lamps on top of that (`shareBesideGlow`). For what else is that close, such as the frame of a lantern, light grows no brighter within half a block (`FULL_LIGHT_DISTANCE`).

### Light Changes

The light denoiser averages about a second, so a lamp that is broken would fade and one that is placed would take as long to arrive. Three steps find out where the light of emitters has changed, after the temporal gradients and the denoiser confidence of NVIDIA's RTXDI ("Computing Denoiser Confidence Inputs using RTXDI"), in code of our own:

1. **Keeping** (`restir_di_spatial_pass.slang`): in every square of 3×3 pixels, one that changes from frame to frame (`sampledPixel`) writes the emitter and point that lit it, its weight, and how bright the light was where it arrived to `LIGHT_SAMPLE`. That is without the angle of the surface (`arrivingLight`), as each frame's jittered ray meets another texel's normal. A hidden emitter is kept with a light of 0.
2. **Comparing** (`light_change_pass.slang`, a thread per square): finds the pixel that was last frame's kept one, by its motion vector, makes sure by last frame's `SURFACE_POINT` that it is the same surface, and lights it with the kept pick again, with one shadow ray. An emitter that is gone gives nothing. That catches lamps that were broken, dimmed, moved (the held one and those of entities) or hidden, and ones that come out from behind something where a pixel had picked them all the same. What is new can't show that way, so `LightGrid` marks emitters that the grid before didn't have (a word per emitter, valid for the grid's first frame, `Feature.NewGrid`) and a light that the player has just taken into its hand (`Feature.NewHeldLight`). Light of such a pick of this frame counts as changed in full. The result is the change and the brighter of all diffuse light now and before.
3. **Confidence** (`light_confidence_pass.slang`, a thread per 12×12 pixels): sums both over 16×16 squares with a tent, so that the changes of single picks only count by their share of the light around them, and turns the share into `(1 − share)⁸`. It blends the fourth roots of that confidence and the one reprojected from the last frame. A low value then lasts for several frames.

`FrameDenoisers` gives `LIGHT_CONFIDENCE` to the light denoiser as both of its confidence inputs (`CommonSettings::isHistoryConfidenceAvailable`, for which `nix/nrd.nix` builds NRD with `NRD_SUPPORTS_HISTORY_CONFIDENCE`), which multiplies how many frames it may average. The temporal pass of ReSTIR DI multiplies its confidence with last frame's image (`lightConfidence` in `reservoir_history.slang`, valid with `Kept.LightConfidence`). Without that, a pick that says "nothing here" would hold a new lamp back, and the pick of a lamp that is gone would dim all others.

It has no setting of its own: it runs whenever emissive lights and one of the denoisers are on. `DebugView.LIGHT_CHANGE` shows the confidence.

### Indirect Light

`gi_diffuse_pass.slang` traces diffuse rays (cosine distribution), as many per pixel as `indirectRays` says, and `gi_specular_pass.slang` a reflected one (visible GGX normals), unless the surface is matte or a plant. Each adds its part of ReSTIR DI's result and runs if `composite_pass.slang` reads its image. Both follow light as a path tracer does (`light_path.slang`): `PathVertex` is a surface that a ray has hit. Its `directLight` picks the sun (or moon) or one emitter, out of 4 from the grid, 2 of entities, and the held one, by brightness for a single shadow ray, and `arrivingLight` goes on along another ray from there. The [radiance cache](#radiance-cache) ends a path early where it knows the light, and stands for all of its further bounces. Emitters are drawn like those of the first ReSTIR pass; `ILightTarget` is what the two do differently. Light is divided by π throughout, so that `color × light` is what leaves a surface.

- **When the cache may answer** (`PathVertex.cachedLight`): a cell averages light over its size, which can reach around a corner or into a shadow. So the wider the beam that a ray stands for is against the cell, the more often the ray takes the cell's light, at random in proportion. A diffuse ray is as wide as it is long, so only those that are shorter than a cell find light for themselves, and that without a further bounce, which took 1.4 to 2.0 ms and changed nothing that could be seen. The beam of a reflection grows with the roughness, so sharp ones light what they show.
- They are two passes because of their registers: the one that also reflects the sky and its clouds needs more of them, and fewer of its waves fit a SIMD.
- Hits get their whole Integrated PBR+ material, although only its color and glow count. The driver drops all that is only about smoothness and reflectance: removing it from the source gives the same machine code statistics.
- Diffuse rays ignore the glow of emissive blocks, because ReSTIR already has their light. Reflected rays see it on smooth surfaces, while ReSTIR provides the highlights on rough ones (`directSpecularShare` fades between roughness 0.2 and 0.4).
- Both images hold light without the surface's color or reflectance, so that the [denoiser](#denoising) doesn't blur textures. `composite_pass.slang` multiplies them by the surface's color and by `specularReflectance` in `brdf.slang`. Spatial DI writes the emissive highlight to `SPECULAR`. After the barrier, GI reads and replaces only its own pixel.
- Rays that leave the world count as sky only on surfaces that have some sky light. Underground they have only found a chunk that isn't loaded.
- Reflected rays share the [translucent layer search](#translucency) and distance fog with reflections in water and glass. Diffuse rays skip the layers. Shadow rays for both kinds of light pick up their tint.
- **A dispatch per diffuse ray** (`ScreenPass.recordRay`): each adds its share to the image of those before it. A loop over them in the shader made a single ray take 2.5 ms instead of 2.0 ms, and two of them 4.8 instead of 4.0 ms (1331×749 traced, Radeon RX 9060 XT, in the overgrown corridor in Mosslorn).

#### ReSTIR PT

With `restirPt`, pixels share the paths that find their indirect light, by the shaders of NVIDIA's RTXDI library (Lin et al., "Generalized Resampled Importance Sampling: Foundations of ReSTIR"). Three passes take the place of `gi_diffuse_pass.slang`:

1. `restir_pt_initial_pass.hlsl` follows a path over up to two more surfaces (`RAB_PathTrace`), which takes the light on each as `gi_diffuse_pass.slang` does and ends where the radiance cache knows it. It keeps the path by what RTXDI needs to repeat it: a seed for its random numbers, the first surface that other pixels can join it at, and the light from there. It runs once per ray, and a later one competes with those before it, by how much light each brings.
2. `restir_pt_temporal_pass.hlsl` picks between that and what the pixel kept last frame, or a neighbour within 3 pixels (RTXDI's permutation sampling). What is kept counts for a frame, and for less where [the light has changed](#light-changes). Its boiling filter drops paths that are far brighter than those of the other 63 pixels of a group. Traces nothing, so like RTXDI's sample it doesn't ask whether something hides the end of the older path.
3. `restir_pt_spatial_pass.hlsl` picks between the pixel's own and that of a neighbour within 32 pixels, or two where a surface has just come into view. Two rays per neighbour find out whether either would get to the end of the other's path. Then it lights the surface with the result. The next frame starts from what it has picked.

- **Why HLSL**: NVIDIA's headers for paths use templates and other things that slangc only takes in files that end in `.hlsl`. The passes are such files and still import our modules, and the headers stay as they are, as their licence asks for. `restir_pt_paths.hlsli` stands in for the one file that Slang can't read.
- **The denoiser's noise**: a path starts in a direction of the spatiotemporal blue noise that all other rays use, and `replaySeed` packs the place and frame of that into RTXDI's seed, so that the path can still be repeated. With RTXDI's own white noise the street by day has more than twice as many blotches after RELAX.
- **History of one frame, not 8** as in RTXDI's sample: a bright sample that stays is what the denoiser takes for the light itself. With 8 frames the street by day has three quarters more blotches after RELAX on a walk.
- **Paths that can't be joined stay with their pixel**: RTXDI would trace a neighbour's path again from here if it leads over a surface that is too close or too smooth to join it at. `RAB_PathTrace` does nothing there, as that takes 1.3 to 2 ms and the picture isn't calmer for it.
- **Reflections of rough surfaces** come from the same paths instead of a ray of their own. `sharedSpecularShare` fades that in between roughness 0.2 and 0.4, like the highlights of ReSTIR DI, as smoother surfaces have no use for what a neighbour mirrors. Up to half of the paths of such a surface go where it mirrors (`reflectedDirection`). `bsdfTimesCosine` adds the highlight to what a path is worth, and the last pass adds it to `SPECULAR`. Paths to the sky are as bright there as the sky looks (`mirroredSkyRatio`), not as the light that surfaces reflect evenly. `gi_specular_pass.slang` traces the smooth part.
- **What is ours**: `restir_pt_bridge.slang` tells RTXDI about surfaces and how they reflect, `restir_pt_paths.hlsli` holds what the three passes share, and `MovedReservoirs`, through which RTXDI reads last frame's reservoirs, moves their positions along with the camera.

### Radiance Cache

The light that falls on the surfaces around the camera, remembered by place (`RadianceCache`, `radiance_cache.slang`), by NVIDIA's SHaRC library: a spatial hash of small cells. A ray that ends on a surface finds it lit already, by everything that has reached it on any number of bounces, and needs no shadow ray of its own. Cells hold light before it meets the surface's color (`SHARC_MATERIAL_DEMODULATION`).

- **Cells** are cubes of a quarter block up to 8 to 16 blocks from the camera. From there on they double in size with the distance, up to 2 blocks (`SCENE_SCALE`, `LEVEL_BIAS`). They lie on a grid of the world, so they stay where they are when the camera moves. Positions are moved 0.01 blocks into the surface first: both sides of a wall one block thick are in different cells and face different ways, and no light gets through.
- **Sides**: SHaRC tells normals apart by the signs of their three axes, which would leave three sides of a block with the same cells along its edges. `CachePlace.hitAt` gives each of the six sides one of the eight combinations, and one each to foliage and to translucent surfaces.
- **Sizes blend by chance** (`cacheAround`): SHaRC picks the size of a cell by the camera's distance, so each access makes that up to twice as far, at random. So no edge shows where two sizes meet, and a place has cells of the next size before it needs them.
- **Table**: 2²⁰ cells of 40 bytes. `cacheKeys` has the 64-bit key of each place, `cacheSums` this frame's light in fixed point, and `cacheCells` the averages. A key can be in any of 16 places in a row, and light without a free one is lost. With `-Psunflower.profile`, `RadianceCache` copies the keys every 240 frames and logs how many places are taken.
- **Update** (`radiance_cache_update_pass.slang`, `followForCache` in `light_path.slang`): one path from one pixel of each block. It leaves the light of the visible surface as the denoisers have smoothed it (`shownLight`). That has all bounces in it, so what the path finds from there on is only for the up to two more surfaces that it meets. Each of those looks for the sun or a lamp twice, with a shadow ray each time (`CACHE_LIGHT_SAMPLES`), as there are few such paths and nothing smooths what reflections in water and glass show of their cells. SHaRC adds what a path finds to the cells of the two surfaces before. The path asks the cache at the second surface that it hits, and at every other first one, and ends there if it knows the light, which is how light gets further bounces. Colors count as 0.9 at most, so the sum always ends. `SHARC_ENABLE_CACHE_RESAMPLING` does the same but only after the shadow ray, and is off.
- **Paths per frame**. A block is 5×5 pixels at 2560×1440, 3×3 where FSR's Performance preset traces a quarter of that, and at most 8×8 (`frame.cachePathSpacing`, `FrameUniforms.CACHE_PATHS`), which is about 147 000 paths a frame. Tracing fewer pixels would leave more cells without samples if the spacing stayed fixed.
- **Resolve** (`radiance_cache_resolve_pass.slang`): one thread per cell adds the fresh light to its average, over 64 frames. A cell that has only found less light than it holds for 32 frames in a row starts over (`SHARC_ENABLE_FADE_ACCELERATION`), so that the light of a broken lamp goes away sooner than that. A cell makes room for others after 100 frames without a path. The pass runs at the end of a frame, so everything that looks for light in the cache finds that of the frame before.
- **Reading it**: `CachePlace.load` takes the cell of a random point of a square as large as a cell around the place, which blends the cells into each other once a denoiser has averaged a few of them. Without a denoiser, on water, on glass and in what they reflect, `loadBlended` blends the 4 closest cells along the surface instead. A cell counts as unknown until it has 5 samples (`SHARC_SAMPLE_NUM_THRESHOLD`), so that a few stray ones, such as those of rays that slip into the edge between two blocks, don't light what is around them.
- **Water and glass**: `translucent_light_pass.slang` adds to the cells of translucent blocks, see [Translucency](#translucency).
- Entities take part like everything else. What one leaves behind as it moves on is on its own sides, in the air, where nothing else reads it.

### Denoising

After the lighting passes, `FrameDenoisers` gives `DIFFUSE` and `SPECULAR` to NVIDIA's NRD. `composite_pass.slang` reads the resulting images. RELAX has a diffuse method, a specular method and a combined method. Switching a signal on or off replaces the light denoiser and clears its history. SIGMA keeps its own history for sun shadows.

RELAX takes and returns linear RGB and distances in blocks, so `composite_pass.slang` reads a noisy image the same way as a denoised one.

- **Inputs**: `VIEW_Z`, `NORMAL_ROUGHNESS`, and `MOTION_VECTORS` as they are in the G-buffer. NRD wants a camera that only turns and moves, and a plain projection. `CameraView` therefore splits its matrix into `worldToView` and `viewToNrdClip`, whose second row is negated because row 0 is at the bottom.
- **Plants** take light as if they faced up. With that normal, NRD would treat blades at the same height as one plane however far apart they stand. `writeNormals` gives NRD the triangle's normal instead. It and `loadVisibleSurface` use `swapPlantNormals` so lighting and the debug views still get both normals.
- **Light**: `denoisableLight` in `color.slang` keeps NaN and extreme values out, which would spread. `withEmissiveLight` in `light_path.slang` adds the light of emitters to both diffuse light and reflections. The hit distance is that of the ray, or that of the lamp where no ray ran.
- **Spatial filtering** — RELAX skips the diffuse prepass (`NrdRelaxSettings`). Its default radius of 30 pixels softens lamp shadows and can spread light between separate platforms at the same height when viewed at a shallow angle. The specular prepass stays on.
- **Raised textures** (`smoothRelief`): the slopes around a raised texel are a pixel or two wide and have normals of their own. The denoiser shares little light between them and the face around them, so they stay noisy and flicker as thin outlines on moss and stone. On matte terrain (`isLitFlat`), the G-buffer therefore keeps the flat normal in `NORMAL_ROUGHNESS` and the slope's in `SURFACE_META`. ReSTIR and the indirect rays light the flat face and write where their light comes from to `DIFFUSE_DIRECTION`. `RELAX_DIFFUSE_SH` smooths both, and `composite_pass.slang` shades the slopes from the result (`relief_light.slang`). It takes the light for one beam and an even part, which slopes don't change, both from the same height above the face. The beam can't be fitted more closely than that: between two lamps their directions cancel out, and an exact fit puts the beam below the face, where flat texels turn dark and slopes up to 4 times too bright. RELAX's reflections then run as a second denoiser, as the combined directional method needs 38 descriptors at once. It returns `DIFFUSE` as brightness and two color differences (`fromYCoCg`).
- **Normals** (`lobeAngleFraction`): 0.9 instead of NRD's 0.5 lets slopes and glossy surfaces with a relief share more light with their surroundings, also without `smoothRelief`.
- **No firefly filter** (`enableAntiFirefly`). Indoors, most indirect light comes with the few rays that find a window or a sunlit wall, and RELAX's filter cut those: a lamp-lit hall kept 86 % of its light and a room lit by sun on its floor 73 %, against 95 and 90 % without the filter. `clampRadiance` in `light_path.slang` already limits what a single ray may bring. A few rays through gaps in foliage can still show as bright dots.
- **History** is a second, and 0.1 s for the fast one that limits it when light changes. NRD counts frames, so both follow the frame rate up to 255 frames. It starts over wherever ReSTIR's does: on a resize, a new world, a teleport, and when the clock jumps.
- **Light changes**: where `LIGHT_CONFIDENCE` is low, NRD keeps that much less of both of its histories, see [Light Changes](#light-changes).
- **Edges** (`history_tolerance_pass.slang`): at an edge, the jitter shows the surface in front and the one behind it in turns, and distant grass is nothing but edges. RELAX drops the history of a pixel whose surface is more than 1 % of the view's height away from the last one's, and then a single ray decided how bright the pixel was. At edges `HISTORY_TOLERANCE` raises that to the whole height (`IN_DISOCCLUSION_THRESHOLD_MIX`). An edge is where 1 / depth bends by more than 1 % between two opposite neighbours. It doesn't on flat surfaces, even on ground that runs away from the camera, so what a broken block uncovers starts over except at its edges. The limit goes back down as the pixel or one of its neighbours moves by a quarter to half a pixel per frame, since the past would then belong to something else and trail behind it.
- **Build options**: `nix/nrd.nix` turns both inputs on. An NRD without them refuses the settings of every frame.
- **Binding**: one push descriptor set per dispatch, as `nix/nrd.nix` merges NRD's register spaces into one. It also gives RELAX's images of directions four components, which writes without a format need for `RGBA16F`. That takes up to 28 of the 32 descriptors that Vulkan 1.4 guarantees. Dispatches read the native resource arrays directly and reuse the previous constant offset when NRD reports an exact match within the sequence.

### Soft Sun Shadows

A sharp shadow needs only the first accepted blocker. The ray still checks cutout alpha and collects tints through water and glass. A soft shadow needs the nearest blocker for SIGMA.

`sun_shadow_pass.slang` sends its ray to another point of the light's disc each frame, along the same low-discrepancy sequence as all other rays (`spatiotemporalNoise`, in turns of 8 frames, which is what SIGMA averages at most). Where that point is below the surface's horizon, the ray goes to the light's middle. A block face that is turned away from the light gets none (`VisibleSurface.isTurnedFrom`), also where the relief of its texture faces the light: a ray from there would start inside the block, where nothing stops it. `directLight` holds lamps to the same. `FrameDenoisers` gives the result to SIGMA, which blurs each pixel by the width of its penumbra.

- **The nearest blocker counts**: the penumbra grows with the distance to it, so these rays look for the closest hit, unlike all other shadow rays.
- **Foliage coverage**. Waving foliage moves its small holes across the receiver from frame to frame, and an alpha test turns each into a flash that SIGMA can't average. So the soft shadow of a visible surface takes `foliageTransmission` (`ray_traversal.slang`) at each leaf instead: the share of the beam's footprint that the texture leaves open. The footprint is a ray cone: the pixel's width, widened by the sun's disc with the distance and by the angle of incidence, two to three texels across. Four gathers read the alpha of mip level 0, as vanilla scales that of the smaller levels to keep the outcome of the alpha test. The shares multiply, which needs `BlasBatch` to visit every cutout triangle once. A partly open leaf counts toward the penumbra even when the ray reaches the sky, and less than `MIN_TRANSMISSION` left stops the ray. Sharp shadows and all other sun rays stay alpha-tested.
- **Tints** of water and glass go through SIGMA as a color (`SIGMA_SHADOW_TRANSLUCENCY`). It stores them with 8 bits per channel, so caustics are scaled down by `MAX_SHARE` and back up (`sun_visibility.slang`).
- **The jitter counts**: SIGMA looks for a pixel's history where the camera ray went through it in this frame and in the last (`NrdFrame.jitter` and `prevJitter`, in pixels as `frame.jitter` has them in the stored image), which holds shadows still under TAA and the upscalers. That is in NRD from 4.18.1 on, which `nix/nrd.nix` pins by revision as no release has it. It reads the history bilinearly (`SIGMA_USE_CATROM`, switched off in `nix/nrd.nix`): the CatRom filter of NRD's own settings overshoots next to an edge, and as the jitter shifts it differently each frame, that adds up to dark and bright outlines around lit grass in a still picture, which moving wipes off.
- **Sharp again**: without `softSunShadows` or without NRD, the ray goes to the light's middle and `composite_pass.slang` reads `SUN_SHADOW` itself.

### Translucency

`translucency_pass.slang` collects the 8 nearest translucent surfaces on the way of a camera ray (`translucent_rays.slang`), lights each by a ray to the sun (water seen from the air by the sun's light in its cells instead) and by the [radiance cache](#radiance-cache), and traces what each reflects. It lays them and the fog in between over each other gamma-encoded, as `AirLayer`s, for the composite pass to put over the opaque surface. `water_glass.slang` has the looks of water and glass, and what they let through.

- **A mirror over a body**: each surface is a mirror image over its own color over what is behind it (`LayerMaterial`). The mirror's share follows Schlick from 15 % straight on, in gamma-encoded light and with the normal of the waves. From within water it takes the angle outside, so the world above shows only in a round window overhead and the rest of the surface mirrors the ground (total reflection). The image is a perfect mirror's, with the disc of the sun in the sky (`skyInMirror`). Ripples that are too small to see spread the sun over more of the water: the same GGX highlight as on blocks (`specularResponse`, `RIPPLE_ROUGHNESS`), wherever the reflected ray gets to the sky. Water's body hides more the longer the way through it is (`waterOpacity`). From within it there is only the mirror, as all of the water is in front of the surface.
- **Picture motion**. Each layer competes with the opaque surface behind it. Its share is its opacity times what the layers in front let through. The opaque surface keeps the remainder. Additive light takes no share. `PictureLayer` projects the winning point in both views for TAA, upscaling, frame generation and the motion debug views. For a bright reflection it extends the view ray behind the mirror by the reflected ray's length. The reflected scene moves at that distance, while the depth for TAA edges stays on the mirror. Lighting and NRD keep the opaque surface's motion and depth.
- **Layer search**. `WaterFilter` finds the nearest water and the nearest other translucent surface. If waves bend the ray, `TurnFilter` checks the rest of the path for layers while finding the opaque hit. With just the water, the G-buffer keeps its hit in `TRANSLUCENT_ADD`. The sparse `translucent_light_pass.slang` reads it first for the cache. After the compute barrier, `translucency_pass.slang` uses it again and replaces it with the light and distance of the layers. Both skip the layer search. The two barycentric weights round to half precision. The triangle and record indices use the finite normal half values, with negative alpha marking the record. The distance in `REFRACTION.w` recovers the position at full precision. Overlapping layers and indices that do not fit use the ordinary search. At zero alpha there is no search and the pass copies the opaque motion and depth.
- **Reflections**. `reflection.slang` uses the same `TurnFilter` for glossy surfaces and translucent mirrors. Only a ray that can see a layer before the opaque hit or sky needs a second traversal. It collects up to eight layers and blends them from front to back using their material opacity. Water, glass and the like get their light from the same cells as those that the camera sees (`cachedLightThrough`), and the sun without a shadow ray. `reflectedFog` uses distance from the mirror for haze and boss fog, and the position in the world for height and the edge of loaded terrain. Immersion, blindness and darkness stay on the camera ray.
- **Light on what a mirror shows** (`lightInPicture`). No denoiser smooths what water and glass reflect. Where the reflected place is in the picture itself, on a surface with the same plane and foliage, the reflection takes the light that the denoisers have left at that pixel. So it has the same shadows and stays as calm. Everywhere else the [radiance cache](#radiance-cache) has to know the light, blended from cells that mix what lies on both sides of an edge. The one fades into the other over the outer 5 % of the picture.

A few rays per pixel for lamps and bounced light would be too noisy on something this clear, and another denoiser too slow. So water, glass, ice, slime, and honey have cells of their own in the radiance cache:

- **Finding it** (`translucent_light_pass.slang`) — One pixel of each block of `frame.cachePathSpacing` chooses a layer uniformly among the translucent blocks it sees. The layer samples one lamp from 8 candidates in the light grid and 2 among entities. A ray along the reflection fills the cells of surfaces that may only show there. Half the time it lights a block of glass, ice or the like on that way instead, if there is one, as it does the layer itself. Reflected water takes vanilla's light where the camera doesn't see it.
- **Both sides count** (`translucent_light.slang`) — Light from behind shows at half strength, except through tinted glass. Two cosine-weighted rays sample bounced light from the front and one from behind where light gets through. They go on as the paths of the cache do.
- **The sun inside water** (`sunInWater`, `takesSunInDepth`): water has its color from the light that it scatters all along the camera's way through it, so a shadow has no outline on its surface. For water that is seen from the air, the same pixel traces one ray to a point of the sun's disc from a random point of that way, which lies as deep as the water's opacity says (`waterDepthAt`). Its cell averages these. Four such rays on every water pixel were tried first and took 20 ms more behind foliage at a low sun.
- **Reading it** (`CachePlace.loadBlended`): `translucency_pass.slang` blends the four closest cells, for what it looks at and for what is reflected, so that no noise is left. Where none of them knows anything, vanilla's light levels and a ray from the surface to the sun stand in.
- **The light in the player's hand** moves too fast for the cache and is worked out per pixel, without a shadow (`heldLightThrough`).
- **Vanilla's light levels** still light particles, whatever is held, and mobs in reflections.

The G-buffer pass bends camera rays at the first water surface and traces on from there, so what lies in `VIEW_Z` is the refracted surface, with the offset in `REFRACTION`.

Shadow rays go on through translucent surfaces and collect their tint (`TintFilter`), all of it in linear light and the same for the sun, for lamps and for the sky:

- **Glass** multiplies the light by `transmittanceOf` at each face. Tinted glass lets nothing through.
- **Water** swallows it with the length of the way (`waterTransmittance`), red more than blue: white light has the biome's water color after 8 blocks, as with the attenuation color and distance of glTF's volumes. The filter subtracts the distances of faces that lead in from those that lead out, in any order. The surface bundles the light into `causticsAt`, which is 1 on average.
- Only the rays of the first ReSTIR pass and of the glow in the air meet nothing but opaque surfaces.

### Sky

`sky.slang` serves everything that sees the sky. All its light is over π, like the rest.

| Function | Used for |
| --- | --- |
| `skyWithDisc` | camera rays |
| `reflectedSky` | reflected rays, with the discs on smooth surfaces |
| `skyLightFrom` | diffuse rays; without the discs, which would give fireflies |
| `skyAmbient` | a whole hemisphere at once, at ray hits and without indirect light |
| `celestialLight` | direct light from `Frame.lightDirection` |

- **Gamma space**: the base colors and formulas in `atmosphere.slang`, `sky.slang`, `fog.slang`, and `celestial.slang` come from Complementary Unbound and use gamma-encoded colors (2.2). They stay in that encoding until the end of a formula. `celestialLight`, `skyLightFrom`, and `reflectedSky` return linear light for the rays.
- **Calibration**: direct light is `(light + ambient)^2.2 − ambient^2.2` and ambient light `ambient^2.2`, using the colors in `SkyPalette`. `skyLightFrom` is half that ambient light and half the visible sky, scaled to the same average.
- **Once per frame**: whatever depends on nothing but the time, the weather, and the place is worked out by `sky_palette_pass.slang`, a dispatch of one thread that writes the uniform buffer `SkyPalette` (256 bytes).
- **Overworld lighting** follows the height of the sun. In `sky_palette_pass.slang`, `applyDayPhases` blends daylight, golden hour, sunset or sunrise, blue hour and night before computing linear ambient light and average sky luminance. Rain fades the changes out. `SkyPalette.horizonFocus` fits beside `linearAmbient` and narrows the warm glow toward the sun in `clearSky`, including for reflected and indirect light.
- **Biome and weather inputs**: `Atmosphere` computes what Iris' custom uniforms hold (`noonFactor`, `rainFactor`, `inDry`, …) and smooths them with the same half-lives.
- **Night vision** — `Atmosphere` takes the tint and strength from Minecraft's lightmap state. Only the shaders for visible surfaces and hands use this light. It stays out of the radiance cache.
- **Handover**: `Atmosphere` switches `lightDirection` from sun to moon when the sun has just set, where `lightStrength` is 0 for both.
- **Tilted path**: sun and moon circle around an axis 40° off the north–south one (`Atmosphere.ORBIT_TILT`).
- **Clouds and night sky**: `clouds.slang` marches through the clouds, see [Clouds](#clouds). `night_sky.slang` adds stars, nebulae, aurora, and rainbows. Overworld stars use the projected width of a traced pixel, including the upscaling ratio. Each of the four nearest cells contributes its share of the pixel after the star brightness threshold, so a small turn moves the light gradually between pixels. `nightHighlight` in `celestial.slang` lifts the bright ridges of the aurora and, by less, the stars of the Overworld and the End. `nightNebula` gives the most gain to the middle tones of the gas before it fades towards the horizon and the moon. The added light levels off in the brightest knots. Both work on gamma-encoded color before the sky or its reflection adds it, for every display.
- **Highlights**: `sunHighlight` in `lit_surface.slang` draws those of sun and moon with the same GGX as everything else. Below a roughness of 0.2, `mirrorShare` hands them over to the reflected rays, which see the disc itself.
- **Nether**: without a sky, its haze lights surfaces along the diffuse rays (`throughHaze`), more the farther they get. This leaves corners darker.

### Clouds

`clouds.slang` has the layer itself, Complementary's noise in 4 octaves, and marches through it in steps of 32 blocks. Where the steps fall is random, so a single march is noisy. `camera_clouds_pass.slang` averages up to 16 marches of a pixel over time, without touching the rest of the picture:

- **A quarter of the pixels** takes a new march each frame, in turns within blocks of 2×2. A thread has a whole block: with one thread per pixel, three of four lanes would wait for the marching one, and nothing would be saved. The frame's noise moves on by 0.619 from one turn of a pixel to the next, so that its marches are spread evenly.
- **All of them** take over last frame's average from where the clouds were then. `PreviousPlace` follows the camera and the wind (`Frame.cloudSecondsPassed`).
- **Edges stay sharp** because a pixel only shares the past of those that see about as much of the clouds (`CloudView`): whether a surface ends the ray within the layer, where, and how far that surface has vanished in the sky. Pixels without any such neighbour march up to 4 times at once, and all pixels up to 8 times, with about 24 samples, if there is no last frame. Pixels behind whose surface all clouds lie are done at once.
- **Near clouds** don't have a single distance: a step farther along the ray they move by fewer pixels. The larger that difference is, the fewer marches of the past count (`MAX_SPREAD`), or they would be drawn out into streaks while flying through them.
- **Rounding**: a half-float image cuts off the bits it can't hold. As an average goes through it every frame, that would darken the clouds by 1 %, so `roundToHalf` rounds to the nearest value first.

`composite_pass.slang` applies blindness, the aurora's glow, and the haze of snowstorms and sandstorms, which need nothing but the average. Reflections take a single march without history (`reflectedClouds`).

**Their shadows** (`cloudShadow`, with `Feature.CloudShadows`) follow the light from a surface up to the middle of the layer and take the density of the cloud there, from the same noise with only its 2 largest octaves: a single point of all 4 puts blotches a few blocks wide on the ground. The thickest cloud keeps 70 % of the sun or moon away. Below a height of 17° the shadows fade and below 6° there are none, as the light then comes through clouds thousands of blocks away.

### Hands

Vanilla draws the player's hands over the finished picture with a single light level. Here they are traced and lit by the world, but still a layer over the picture (`tracedHands`, `HandLayerPass`). The traced picture has all of the world that way, also behind the hands, which the [frame warp](#frame-warp) and [generated frames](#frame-generation) need: both show what a hand has hidden a moment ago.

- **Capture**: As soon as the traced view is known, `SunflowerRenderer.captureHands` submits the hands once through `GameRendererMixin` (`HandSubmitter`). Hidden hands skip placement. Visible hands use Minecraft's cached 3D HUD projection. Vanilla's poses go to the overlay collector. `DynamicVertexConsumer` applies `HandPlacement` to traced vertices as it writes them. `HandPlacement` projects each primitive after its edges expand and before quads split into triangles. The corners give the rectangle of the display that the hands are in (`HandArea`), which is all that the passes below cover. Without hands (third person, a hidden HUD, a spectator) there is none, and nothing runs.
- **Placement**: Shrunk to 0.3 around the eye, they look the same but reach no farther than the distance that the player keeps from walls, so they are never in one. Vanilla's field of view for them is a fixed one; `CameraView.fromOverlay` moves the finished vertices so that they land on the same pixels, and leaves the normals alone.
- **Own instance masks** (`MASK_HAND`, `MASK_HAND_TRANSLUCENT`), which only the rays of `hand_pass.slang` meet. No ray of the world's passes does, so the world is complete without them.
- **Light at the camera** (`hand_light_pass.slang`, `eye_light.slang`) — One group of 64 threads gathers light for the hands, alongside the rays for indirect light. Its 512 rays lie on a spherical Fibonacci grid fixed in world space. They follow `lightAlong` as the radiance cache does, lighting what they hit even outside the picture. Each thread also samples a lamp and a distinct point on an 8×8 grid mapped to the sun's disc. Keeping those directions steady prevents a gap in the leaves from lighting the whole hand on random frames. `EyeLight` keeps nine spherical harmonics for all of that, plus the sun's share (160 bytes on the GPU). They follow the light with a time constant of 0.15 s. With diffuse GI off, the hands still take diffuse light from lamps and glossy surfaces can still reflect the environment.
- **Picture** (`hand_pass.slang`): for each pixel of the hands' area, four camera rays (a rotated grid) meet the hands at the display's resolution, without jitter, and no farther than a block away. Each is shaded like a pixel of the composite pass (`litSurface` in `lit_surface.slang`, which both use): the sun by its share at the camera, diffuse light from the harmonics by the surface's normal, reflections from the harmonics along the mirrored ray, the glow of what it holds, and the enchantment glint. See-through layers in front (held glass) are mixed gamma-encoded as `translucency_pass.slang` does. Then each sample is exposed and graded like the picture (`grading.slang`, with the exposure that eye adaptation left on the GPU), the four are averaged, and vignette and dither follow. The result is an `RGBA8` image of the display's size with colors multiplied by alpha.
- **Glow** (`hand_glow_source_pass.slang`, `Bloom`, `hand_glow_pass.slang`): bloom runs before the hands exist, and a glow in the picture would be turned and generated with the world while the torch stays in place. So a hand that holds a light (`LightGrid.heldLight`) gets a bloom of its own, with bloom on. `hand_pass.slang` also writes its pixels before grading (`RGBA16F`, exposed, multiplied by alpha), these are halved into a second `Bloom` like the picture's own, and one dispatch at a quarter of the display grades the result (`glowShare`) and stores it as the linear light that it adds to the display. The images stay allocated while bloom is on, so taking a torch in hand doesn't wait for new ones. As in the picture, the hands themselves give up that share of their light.
- **Overlay** (`hand_overlay_pass.slang`, `GraphicsPipeline.Output.OVERLAY`): at the head of vanilla's `render3dHud`, where vanilla's own hands would follow, `SunflowerRenderer.endWorld` lays that picture over the main target, after frame generation has taken its copy of the world. The block outline, particles, and everything else of the world are behind the hands by then without any depth. The attachment blends premultiplied hand colors and accumulates coverage in alpha. The glow contributes color alone. Only glow needs a picture of the world for linear-light composition. It reuses the SDR frame generator's snapshot when available and otherwise copies the whole display. Hand lighting borrows the graded image after its last post-processing read.
- **Held light**: Its place in the world has nothing to do with where the torch is on screen, so `heldLightOnHand` lights hands without any rays, and the lamp that `hand_light_pass.slang` draws is never the held one.
- **What vanilla still draws**: The same submission leaves overlays such as names on maps in vanilla's hand storage. Only those need a hand pass after the overlay. Vanilla draws them without submitting the models a second time. In a buffer view vanilla draws its own hands.

### Temporal Anti-Aliasing

`TemporalAntiAliasingPass` (`taa_pass.slang`) shares a 10×10 tile of colors and motion across each 8×8 group and averages the composite pass' linear light over up to 24 frames. Their camera rays go through 16 points of each pixel (Halton 2, 3).

- **This frame's color** is that of 3×3 pixels, weighed by how near their rays passed the middle of the pixel. The history is read with a Catmull-Rom filter, which doesn't blur it more with every frame.
- **Motion** is that of the nearest surface in `PICTURE_MOTION` within 3×3 pixels, so that edges move along with what they belong to.
- **What has changed** is told by the mean and deviation of the 3×3 pixels, in YCoCg. An average that is off by more than 2.5 deviations is pulled back, or 1.25 from 8 pixels of motion per frame on, and then counts as fewer frames. The wide limit keeps leaves from shimmering, the narrow one keeps moving things from leaving a trail.
- **Light is compressed** by `1 / (1 + luma)` while it is averaged, as a single bright sample would outweigh all others.

### Upscaling

With `upscaling` set, `Upscaler` (`render/upscale/`) takes the place of `TemporalAntiAliasingPass` with the `Upscaling` that `upscaler` names. An `Upscaling` is one vendor's upscaler: it makes a context for a pair of sizes, which records the upscaling of a frame from the same images whoever's it is (`Upscaling.Frame`). `Upscaler` owns the picture and what the vendors share, and `Choices` loads each vendor's library when it is first chosen and gives it up for the session once it has failed. There are `FsrUpscaling`, once for FSR 4 and once for FSR 3.1 (`FsrVersion`), and `DlssUpscaling` (see [DLSS](#dlss-never-run)). With any of them, `FrameTargets` and everything up to the composite pass are smaller than the picture by the mode's ratio (`UpscalingMode`, or the vendor's own through `Upscaling.ratio`), and the vendor makes the scene's linear light at the picture's size (`Frame.pictureSize`) from it. The rest of this section is about AMD's FSR 4.1.2, and about FSR 3.1 where it differs.

- **The library** is [fsr4up-vk](https://github.com/auz466/fsr4up-vk), an independent Linux library that answers AMD's FSR API with the shaders and the network data of AMD's own Windows DLL, which its build only reads (`nix/linux/fsr4up.nix`). `FsrLibrary` calls it through `java.lang.foreign`. It records its dispatches into the frame's command buffer.
- **FSR 3.1** runs on any GPU. On Linux its library is AMD's own source of the FidelityFX SDK 1.1.4, the last release with a Vulkan backend, built by `nix/linux/fsr3.nix` into `amd_fidelityfx_vk.so` with the 3.1.4 upscaler and frame generation in one file; `nix/linux/fsr3/linux.patch` makes it build with GCC, take the structs of SDK 2.4 that `FsrLibrary` fills, and fixes five faults of AMD's Vulkan backend. On Windows AMD's signed DLLs hold FSR 4 and FSR 3.1 both. `FfxApi.versionId` asks a library which versions it has for this device and picks the newest of the wanted generation, so one binding serves all four files.
- **What FSR 3.1 wants on top**: the camera's near and far distances and vertical angle (`CameraView.lens`), and the time since the last frame. `Upscaling.Frame` carries them for every vendor.
- **Exposure**: both measure it themselves (`FFX_UPSCALE_ENABLE_AUTO_EXPOSURE`), as DLSS does. They get the light before the eyes adapt to it, and FSR 4 takes light of unknown brightness for darker than it is, which makes it shimmer more in motion.
- **Barriers**: no vendor says which stages its first and last commands run in, and AMD's FSR 3.1 leaves its pictures at the compute stage, so `Upscaler` and `FramePresenter` put `Barriers.aroundVendorCommands` before and after whatever a vendor records.
- **Shaders on Linux**: the ports take AMD's SPIR-V out of its DLL, and `nix/linux/fsr4_spirv.py` changes what Vulkan's validation turns down on Mesa before they embed it. The networks convert between matrices through `VK_EXT_cooperative_matrix_maintenance1` in place of NVIDIA's extension, which RADV doesn't have. In the upscaler, stores of image handles that nothing reads are dropped, and writes of three components to four-component images get an alpha of 1. Every changed module has to pass `spirv-val`. The frame generation gets a barrier after every pass: upstream lets a pass that clears a tensor's border share the barrier of the pass before it, though both may write the same words of a scratch buffer.
- **The device** needs `RayTracingFeatures.FSR_4`, an optional feature set: cooperative matrices, 8-bit floats, 8- and 16-bit integers, 16-bit floats and storage, variable pointers, subgroup size control, compute shader derivatives for the pass that measures the exposure, and the Vulkan memory model. The last one changes what our own shaders' atomics need, hence `vulkanMemoryModelDeviceScope`. On Linux it needs `FSR_4_ON_LINUX` too, for those matrix conversions. FSR 3.1 needs `RayTracingFeatures.FSR_3` instead, optional too: 16-bit integers and floats in shaders, and subgroup size control with full subgroups.
- **Inputs**: `targets.color`, `Target.DEPTH` (reverse-Z) and `Target.PICTURE_MOTION`. The jitter has the opposite sign of `Frame.jitter`, and its Halton sequence is 8 × ratio² frames long, as FSR asks for.
- **After it**, exposure and FXAA work at the upscaled picture's size. Post-processing reads the traced `VIEW_Z` and `TRANSLUCENT_ADD` through `tracedPixel`. The frame warp and display mapping output the display's size. `picture_pass.slang` and `frame_warp_pass.slang` stretch the original traced depth.
- **Textures** are filtered for the pixels that are traced (`Frame.pixelSpread`), so that the upscaler gets no more detail than a pixel can hold.
- **Sizes**: one FSR context per pair of sizes, destroyed through `queueForDestroy` as it doesn't wait for the GPU. Debug views are traced in full.

### Fog and Volumetrics

Whatever has a closed form is worked out per pixel in `fog.slang`; only what needs to be marched goes through the half-resolution `volumetric_pass.slang`. What light reaches the air is found before that, in a grid.

#### The Grid of the Air

The Nether storm uses noise alone. Without colored light fog it keeps the half-resolution outputs and skips the grid, its history and both grid passes. Two small volume views fill the unused sampler bindings.

`air_grid.slang` divides the first 188 blocks before the camera into columns of 8×8 pixels and 64 slices, thin ones up close. `air_light_pass.slang` keeps for each cell how much of the sun or the moon reaches it, and how much glow there is from emissive blocks:

- **Places, not pixels**: a cell's average comes from where its part of the world was in last frame's grid, so it stays right however the camera moves. An average of finished pixels would need one distance for all the light along a ray, and leave trails and grain at edges.
- **Nothing that depends on the view** is in it, such as how strong shafts are or the tint of water before them. So it stays valid when the camera enters or leaves water. Composite samples the half-resolution images directly with a depth-aware 6×6 filter.
- **Samples**: a point of the cell each frame with a shadow ray to the sun. For the glow, 8 drawn emitters are integrated along the cell's depth, and one ray to one of them decides about their shadows. The smoothed traced frame rate used by NRD sets the averaging windows to a quarter second for the sun (4–16 frames) and half a second for glow (8–32). Cells that have just come into view take 4 samples at once.
- **Foliage** lets the sun through by `foliageTransmission` as in [soft shadows](#soft-sun-shadows), with the column's width as the beam's.
- **Glow history** comes from four points around the reprojected cell center. The points form a tetrahedron with two samples a quarter cell to each side along every axis. This keeps the filter centered as the camera moves. The shader averages glow and coverage together before dividing out the empty space. Sunlight is stored times its frame count, which is 0 in empty cells, so the history and the march divide the count out of the filtered sample as the glow's coverage (`filledShare`), and sunlight needs no glow volume.
- **Dim lights glow dimly**: `BlockEmitters` limits the haze of a block by its light level. Emitters are drawn by the light they cast, so one with far more haze than that, such as a mushroom at level 1, would show as bright specks.
- **No edges in the dark**: the fourth root makes even the last of a glow visible. So it fades to nothing 16 blocks from its emitter, and `LIGHT_FOG` holds the square of the result, as the format rounds the fourth power of faint light to 0.
- **Hidden cells are empty**: `air_reach_pass.slang` finds how far each column can be seen, and cells behind that of all neighbours trace nothing (`isSeen`), which more than halves the cost. Their alpha is 0, so that they don't darken what is sampled between them and others (`filledShare`).

| Part | Where | How |
| --- | --- | --- |
| Distance haze | `fog.slang` | exponential, thinner with the height of the surface above Y = 63; in the colors of the sky above and below the horizon |
| Cave fog | `fog.slang` | `caveFactor` of the camera |
| Border fog | `fog.slang` | into `skyGamma` of the same direction, so that it meets the sky without a seam |
| Boss fog | `fog.slang` | Linear over the camera's environmental fog range in air. Blindness and darkness take precedence. |
| Water, lava, powder snow, blindness | `fog.slang` | exponential, instead of the above or on top |
| Lightshafts | `volumetric_pass.slang` | adds up the slices of the grid, and one step beyond it without shadows; smoke is three octaves of noise for every slice, each of which counts less the shorter its features are against the slice, so that distant smoke doesn't flicker as the camera moves along the ray |
| Colored light fog | `volumetric_pass.slang` | adds up the slices of the grid up to 128 blocks |
| Nether storm | `dimension_volumes.slang` | a step every 8 blocks through noise, no rays |
| End beams | `volumetric_pass.slang`, shape in `dimension_volumes.slang` | 46 steps with the light of the grid, 15 more without |

- **An emitter's glow** follows the steady state of Complementary's flooded light, `exp(−0.648 r) × 0.396 / r`. It is integrated over a piece of the camera ray at 3 points that are evenly spaced in `asinh`, and the point for the shadow ray is drawn in proportion to it.
- **Entering or leaving water, lava, or powder snow** makes the averages of the clouds and TAA start over (`sameMedium` in `FrameUniforms`). Under water, the sky that clouds fade into is too bright until the composite pass dims it, so their average would show as a pale ghost above the surface.
- **Upsampling**: `composite_pass.slang` blends 6×6 texels with a tent filter, leaving out those more than about 6 % off in depth. Where none is left, it takes the one closest in depth.
- **Order, back to front** (`throughAir` in `composite_pass.slang`): the lit surface is gamma-encoded, then come the fog, the clouds and the translucent surfaces with the fog in front of them (whichever is farther away first), the rainbow, the Nether's storm, the light fog, and rain or snow, all mixed in that encoding. Lightshafts and beams are added to the decoded, linear result.
- **World-anchored noise** comes from Complementary's own noise image (`NoiseTexture`, `noise_texture.slang`), and the waves of water from its `cloud-water.png`, as their shapes depend on them. **Both belong to Complementary and must not be redistributed**, see the README. The noise uses `Frame.cameraWorldPosition`, which repeats every 64,000 blocks to stay exact in floats.
- **Scene-aware shafts**: With volumetric light enabled, `LightshaftSense` samples the heightmap around the camera 15 times a second and adjusts `Frame.lightshaftSense` gradually.

### Post-Processing

`PostProcessPass` owns the exposed HDR picture and its history. Exposure, anti-aliasing and the frame warp use the same FP16 pictures on every display. `Bloom` has images only while it runs, in packed 11/11/10-bit RGB. FXAA, hands and HDR share one FP16 scratch image when any of them needs it. Views of individual buffers skip post-processing to show exact values.

1. `eye_adaptation_pass.slang` sorts the brightness of 64 × 64 places into a histogram, and averages it without its darkest 30 % and brightest 5 %. The exposure moves towards the one that would make this as bright as such surroundings usually are, as far as the strength in the settings allows. These usual values (`usualBrightness`) depend on the sun, rain, the sky light at the camera, and the dimension, and were measured in pictures that looked right. Without them, nights would turn gray. The exposure stays in a buffer on the GPU (`EyeAdaptation`), and covers half of the way in 0.35 s when it gets darker and in 1.1 s when it gets brighter. A single group, 0.01 ms.
2. `bloom_extract_pass.slang` halves the scene, brighter where the air is thick (`bloom_fog.slang`), and keeps single pixels that are far brighter than their neighbours from flashing.
3. `Bloom` halves that level by level (`bloom_downsample_pass.slang`) and adds the levels up again from the smallest one (`bloom_upsample_pass.slang`), after the dual filter of Bjørge ("Bandwidth-Efficient Rendering"). Its samples overlap, so a small light glows steadily as it moves. The number of levels follows the height of the picture, so light spreads as far on every display. The hands have a `Bloom` of their own.
4. `post_expose_pass.slang` mixes in bloom and applies exposure in linear light. It encodes the result in gamma space for filtering, with luma in alpha. Light above white stays in the picture.
5. `fxaa_pass.slang` looks for edges in that luma and shifts the pixels along them towards the other side. Thin details get a light blur. An upscaler smooths edges itself, so the exposure pass then writes the picture directly. While frame warp is on, two images take turns to keep the previous picture available.
6. After the warp, `HdrOutput.show` draws a fullscreen triangle into vanilla's color and depth targets. Most SDR frames need only that draw. The draw and the separate backdrop pass share `display_mapping.slang`. It sharpens the exposed picture, twice as much after TAA, then decodes it to linear light for tonemapping and color grading. The curve bends the channels separately. `withHueOf` moves the middle channel back towards the original hue by `hueKeeping`, leaving the weakest and strongest channels as the grade made them. The vignette and the warp's debug tints follow in screen space. The hands share the grading functions and stay within paper white.

### Frame Warp

`SunflowerRenderer.render()` splits the frame into three submissions if `FrameWarp.beginFrame` finds a camera that the mouse turns: first person, mouse grabbed, no screen, no internal buffer view.

1. **First submit** — everything up to the exposed picture, including the light at the camera for the hands. `EarlySubmit` ends vanilla's open command buffers, submits them with a timeline semaphore of its own, and waits for it (5 s at most). Vanilla's rings of command pools, transient memory, and deferred destruction don't move on, because this is still the same frame to them. The semaphore for acquiring the swapchain image isn't involved, as vanilla only waits for it when it presents.
2. **Late latch**: `LateLatch` adds what `MouseHandler` has accumulated to the mouse events that still wait in SDL's queue, and applies vanilla's sensitivity and its limits of pitch and yaw. It only *peeks* at the events. Vanilla applies the same movement to the player before the next frame, so nothing is turned twice or lost.
3. **Second submit** — the hand layer in screen space, `frame_warp_pass.slang`, display mapping and depth output in `HdrOutput.show`, and `SelectionOutlinePass`, all for the turned view. With zero lead and zero late turn display mapping crops the integer margin directly. Depth and selection outlines use the centered coordinates. Generation and edge history keep the original wider view. `FrameWarp.submitPicture` sends these commands to the same queue without waiting for them.
4. **Vanilla's submit** — the overlays and HUD can be recorded while the GPU works on the turned picture. Vanilla presents the finished frame as usual.

- **Margin**: `FrameWarp.tracedPixels` adds the same whole number of pixels on both sides, and `CameraView.widened` shortens the focal length by as much. A pixel covers the same angle as without, so mip levels and everything else measured in pixels stay the same, and a picture that isn't turned is cut out pixel by pixel. The vignette stays centered on the screen.
- **The allocated margin only depends on settings.** With a screen open, in third person or with the cinematic camera, `FrameWarp` keeps four traced pixels per side for the filters where space permits. The rest of the margin gets sky depth and no camera rays or cloud marches. The composite pass extends the last traced color for bloom. The next turn can still use the previous view for motion, but skips the incomplete margin when filling exposed edges.
- **Lead**: `TurnPredictor` follows how fast vanilla's camera turns, and `FrameWarp.beginFrame` traces ahead by that speed times how long the last frame took from there to its late latch, times the setting, at most 12° sideways and 8° up or down. It drops to nothing as soon as the mouse stops or turns around. Only the traced `CameraView` gets it, never the player. `FrameUniforms` remembers that view as the previous one, so motion vectors are exact, and the warp turns from it to the latched one, so a wrong guess leaves no trace but the edge that it missed.
- **Culling**: vanilla leaves out entities, block entities, and particles that its camera doesn't see. `CameraMixin` widens that to everything that may be traced.
- **Only rotation**: the eye stays where it was, so a pixel's ray alone decides where it lands, and no surface gets in front of another. Depth is only needed to write the turned one and to find things in the last picture.
- **Edges, in this order**: the traced picture with a Catmull-Rom filter; the last picture as it was traced, found by stepping through its depth as the camera may have moved; what is inside of the edge, mirrored, stretched, and blurred along it. Each fades into the next over 12 pixels.
- **Vanilla's overlays** have uploaded their vertices and view rotation long before, so `FrameWarp.turnVanilla` replaces the projection matrix instead. The HUD sets its own afterwards.
- **The player's [hands](#hands)** aren't in the picture that is turned. They are traced for where vanilla would draw them and laid over the turned picture, so they stay in place and the world behind them is real.
- **History is untouched**: motion vectors, reservoirs, and the previous picture all belong to traced views, never to turned ones.

### Frame Generation

With `frameGeneration` set, every traced frame is shown twice as two pictures: one that the `FrameGeneration` named by `frameGenerator` makes halfway between the last frame and this one, and half a frame later the frame itself. A `FrameGeneration` is one vendor's way of making that picture, as an `Upscaling` is one vendor's upscaler; there are `FsrFrameGeneration`, AMD's FSR Frame Generation 4.0.2 or that of FSR 3.1, which the steps below name, and `DlssFrameGeneration` (see [DLSS](#dlss-never-run)), which takes the same inputs. Vanilla owns the swapchain and shows one image of it per frame, so `VulkanGpuSurfaceMixin` calls `FramePresenter` where vanilla makes the swapchain and where it acquires, fills, and presents an image.

1. **`FrameGenerator.beginFrame`**, from `SunflowerRenderer.render()` once it is known what the display gets to see, which is after the late latch with the [frame warp](#frame-warp): one context per generator, size of the display and color space of the swapchain.
2. **`GenerationInputsPass.record`**, with the picture that goes to vanilla's main target: the depth and two FP16 motion channels of that picture (`generation_world_pass.slang`). Without frame warp at native resolution the generator takes `DEPTH` and `PICTURE_MOTION` directly.
3. **`FrameGenerator.keepWorldPicture`**, from `SunflowerRenderer.endWorld` at the head of vanilla's `render3dHud`: the main target by then has the world and vanilla's overlays in it and nothing else, and a copy of it is the picture that the network moves. For an HDR display the copy is encoded as the display takes it (see [HDR Output](#hdr-output-experimental)). What is drawn afterwards stays in place on screen (the [hands](#hands), effects like fire before the eyes, the crosshair of F3, the HUD), and the network takes it from the finished frame as it is, which is what FSR's HUD-less color is for.
4. **`FramePresenter.showBetween`**, before vanilla blits its main target to the swapchain image of the frame: acquires a second image with a semaphore of its own, records FSR's dispatches (`FrameGenerator.record`) and a blit of its picture to that image into a command buffer of vanilla's encoder, and has the submission signal vanilla's present semaphore of that image and a timeline semaphore that counts generated pictures. Vanilla's own blit follows in the same submission.
5. **`FramePresenter.present`**, in place of vanilla's `vkQueuePresentKHR`: hands both images to `FramePacer`. Its thread waits for the timeline semaphore, presents the generated picture, sleeps for half of the average time between frames, and presents the frame. The render thread goes on with the next frame in the meantime.

- **The library** is [fsr4fg-vk](https://github.com/auz466/fsr4fg-vk), by the author of fsr4up-vk and built the same way from AMD's Windows DLL (`nix/linux/fsr4fg.nix`). It only makes the picture: presenting and pacing, which AMD's own swapchain does on Windows, are ours. `FsrFrameGenerationLibrary` calls it through `java.lang.foreign`. FSR 3.1's frame generation comes from the same library as its upscaler (see [Upscaling](#upscaling)), built without AMD's swapchain, and is told the time since the last frame and the rectangle that the picture fills, which FSR 4 does without.
- **The device** needs `RayTracingFeatures.FSR_4` and `FSR_4_FRAME_GENERATION`, both optional: on top of what upscaling needs, 64-bit integers and 64-bit atomics on images. FSR 3.1's needs `FSR_3` alone.
- **Inputs are those of the shown picture**, all at the display's size: depth, motion vectors, the world picture, and the finished frame as vanilla's main target has it (`RGBA8`, sRGB) or as an HDR display gets it (`RGBA16F`), with the camera of the shown view as a position, three axes, near and far distance, and vertical angle. FSR's y axis points to row 0 of the images, which is the bottom of the screen in vanilla's main target, so it gets our down. Positions are counted from an anchor that follows the camera in steps of 4096 blocks, as they are floats.
- **Warp first, then generate**: the generated picture lies between two pictures that the display shows, each of which the warp may have turned by another angle. A traced motion vector leads from this frame's traced picture to the last one's, so `generation_world_pass.slang` goes from the shown pixel to the traced one, along the vector, and through the last frame's turn to where that was shown (`SunflowerRenderer.previousShown`). All three steps are matrices from clip space to clip space that don't depend on depth, as each pair of views shares an eye. The depth is that of the turned view. Without the warp the matrices change nothing.
- **Hands are no part of what the network moves.** They stay in place on screen while the world behind them moves, and a network that has to move both leaves the outline of one in the other. As a [layer of their own](#hands) they are missing from depth, motion vectors, and world picture, all of which show the world behind them as it was traced. They differ between the world picture and the finished frame, so the network takes them from the frame like a HUD.
- **One thread at a time** may use a queue or a swapchain. `FramePacer.exclusively` is the lock for the pacer's presents, vanilla's submissions (`VulkanQueueSubmissionMixin`, which also covers both early submissions of the frame warp), and acquiring images. Whoever acquires while the pacer has pictures to show polls instead of waiting, because the pacer is what frees images. An interrupted render thread finishes draining the queue before destroying the swapchain and joins the pacer before releasing its semaphores.
- **Swapchain images**: two frames can have two images each on their way while vanilla acquires one for the next, so the swapchain is made with four more than the surface's minimum (`FramePresenter.imageCount`). `isSuboptimal` reports a swapchain that was made for the other state of the setting, which makes vanilla replace it before the next frame. `showBetween` waits until the frame before the last one is shown in full.
- **Pacing** uses the timestamps just before `vkQueuePresentKHR` under the queue lock. The next generated present establishes the midpoint the traced frame should have met. F3 reports smoothed absolute midpoint error, the previous second's peak and the number of traced presents over 1 ms past their scheduled deadlines. A gap of 250 ms or a drained queue before a vanilla frame clears timing history. With `limitGeneratedFrames`, the render thread caps the current `GameRenderState.framerateLimit` at half the active refresh rate on frames with a generated picture. Minecraft refreshes that field from its own options each frame.
- **Order of the pictures**: a frame without a generated picture (a screen without the world, a debug view, a failed acquire) is presented by vanilla, after `finishPresents` has waited for the pairs before it. `destroySwapchain` waits the same way. What presenting returns on the pacer's thread reaches vanilla before it acquires the next image.
- **Resets**: the first frame after a context is made, after `resetHistory`, after a frame that wasn't generated or whose views are unknown, and after the anchor moves is not compared with the one before. `FrameGenerator.endWorld` runs every frame before the GUI, also without a world, and drops a scene whose world picture didn't come.

### HDR Output (experimental)

**Display Output** selects SDR or HDR (Auto). The `hdr` setting and profiles store that choice as a boolean. Only display mapping and presentation depend on it. Vanilla draws its overlays, hands and HUD onto its 8-bit main target in both modes.

- **The swapchain**: `VulkanInstanceMixin` enables `VK_EXT_swapchain_colorspace` where the driver has it. Where vanilla makes its swapchain, `VulkanGpuSurfaceMixin` has `HdrDisplay.chooseFormat` give it a 10-bit format with the PQ curve (HDR10) if the surface lists one that a blit can fill, or else FP16 with linear scRGB, or else leaves vanilla's SDR format. It asks again for every swapchain, as the formats follow the display that the window is on, and vanilla makes a new one when the setting changes (`wantsOtherSwapchain`, through `isSuboptimal`). If the swapchain can't be made with the HDR format, vanilla's own is tried. When the renderer closes, `HdrDisplay` leaves any final swapchain and blit to vanilla so the last frame cannot allocate another HDR image.
- **Display mapping**: `display_mapping.slang` gets the peak brightness divided by paper white as a push constant. Zero selects the SDR curve and dithering to `RGBA8`. For HDR, `tonemap` keeps Lottes' curve up to middle gray and continues with a Reinhard shoulder of the same slope approaching the peak. `graded` fades only very bright light to white. The settings screen and System & Compatibility report why HDR is unavailable if the output stays SDR.
- **The backdrop**: `post_final_pass.slang` makes a separate 8-bit picture only for HDR, the brightness view or a selection outline that samples the world. The final draw takes its color from that image when present. Buffer views supply their own 8-bit colors. On HDR output the backdrop starts with zero alpha. Hands and vanilla’s translucent overlays blend their coverage into that channel. Hand glow adds light without adding coverage. The full picture in extended sRGB goes into the top left of an FP16 scratch image, with 1 at paper white. FXAA and hand lighting use that image earlier in the frame. Nothing overwrites it until presentation ends.
- **The display** (`hdr_present_pass.slang`): `VulkanGpuSurfaceMixin` swaps the source of vanilla's blit for an FP16 image that `HdrOutput.present` writes first. The uncovered fraction of the difference between the FP16 world and its 8-bit backdrop is added to the main target in display space. Opaque overlays and menus stay at paper white, including without a world. The result is Rec. 2020 with PQ for HDR10, or linear with 1 for 80 nits for scRGB, and no brighter than the peak.
- **World border warning**: `HudMixin` leaves the darkening of corners to Sunflower's vignette. It gives vanilla zero for the ordinary darkness when the HUD works out the tint, leaving only the red warning near the world border. In SDR vanilla draws the warning itself. In HDR the warning must also darken light above paper white. `post_final_pass.slang` applies it once before writing both images (`hdr_vignette.slang`).
- **Frame generation** gets its pictures as the display does. `HdrOutput.encode` writes the main target into the generator's world picture before hands and HUD are on it, and the finished frame is the image that `present` writes, which the generator reads before vanilla's blit shows it. Both and the generated picture are FP16. FSR is told the transfer function and the peak brightness, NGX that the colors are HDR. With another color space of the swapchain the generator makes a new context.
- **`DebugView.HDR_BRIGHTNESS`**: the frame as it is without a debug view, but for generated frames. `post_final_pass.slang` writes how bright the display shows each pixel into the backdrop instead of the picture: gray up to paper white, then from blue through cyan, green and yellow to red at the peak, in equal steps of nits. `present` then shows the main target as it is. On an SDR display the picture is graded for the headroom of the settings all the same, so the view shows what an HDR display would get. The view enables the paper white and peak brightness controls on SDR too.

### DLSS (never run)

`DlssUpscaling` and `DlssFrameGeneration` are NVIDIA's DLSS Super Resolution and DLSS Frame Generation of the DLSS SDK 310.9.16, called through NGX's own C API without Streamline, which NVIDIA recommends but doesn't require. Written on an AMD GPU, so nothing below has been run; `docs/limitations.md` lists what is assumed.

- **The library**: NVIDIA ships NGX's entry points only as a static library. `nix/linux/ngx.nix` links it, unchanged and with the linker alone, into `libnvsdk_ngx.so`, with NVIDIA's `libnvidia-ngx-dlss.so.310.9.16` and `libnvidia-ngx-dlssg.so.310.9.16` beside it. `nix/windows/ngx.nix` does the same for Windows with lld-link and Microsoft's libraries from nixpkgs' `windows.sdk` (`nvsdk_ngx.dll`, with the static C runtime), next to `nvngx_dlss.dll` and `nvngx_dlssg.dll`. Its exports are every `NVSDK_NGX_*` function that NVIDIA's library defines, but for those of Direct3D and CUDA. NGX loads the feature libraries from the folder that the NGX library is in, and the NGX core from NVIDIA's driver.
- **One NGX per device**: `Ngx`, owned by `SunflowerRenderer`, initialises NGX when DLSS is first chosen and only on an NVIDIA GPU, asks the driver whether a feature can run and why not, and shuts NGX down through `queueForDestroy` after the features have been released. Its log goes to the game's log (`NGX: …`) and to `sunflower/ngx`.
- **The device** gets `RayTracingFeatures.DLSS` where it has it: `VK_NVX_binary_import`, `VK_NVX_image_view_handle`, `VK_KHR_push_descriptor`, and `VK_KHR_buffer_device_address`, the list that NGX's own library asks for. It is fixed rather than asked from NGX, as NGX can only be asked once vanilla has made the device; `Ngx` then logs what it would have wanted besides.
- **Barriers**: NGX records its commands into the frame's command buffer without saying in which stages they run, so `Barriers.aroundVendorCommands` orders them against everything of ours, before and after, as for every vendor (`Upscaler`, `FramePresenter`). Images stay in `GENERAL`, as everywhere.
- **Upscaling** gets the same images as FSR, the motion vectors scaled to pixels, the jitter with the sign FSR takes (`-Dsunflower.dlssFlipJitter=true` turns it round), reverse-Z depth, HDR input, and NGX's own exposure. NATIVE is DLAA.
- **Frame generation** gets the finished frame (through an image view made each frame, of vanilla's main target or of what an HDR display gets), the world picture as the HUD-less color, the depth, the motion vectors in UV, the picture to write, and the camera: matrices from view to clip space and from this frame's clip space to the last one's, with the y axis flipped as NGX takes row 0 for the top, and the camera's position and axes as FSR gets them.

## Package Layout

```text
src/
├── main/java/com/synsenetwork/sunflower/
│   └── Sunflower.java                    # Mod ID & logger
├── client/java/com/synsenetwork/sunflower/client/
│   ├── SunflowerClient.java              # Lifecycle hooks, F7/F8/F9/F10 keys, BEFORE_RENDER_PASS hook
│   ├── config/                           # YetAnotherConfigLib config, settings screen & Mod Menu hook
│   ├── loading/                          # Holds Minecraft's loading screen until the shaders are compiled
│   ├── mixin/                            # Hooks into vanilla, in folders like its packages
│   ├── vulkan/                           # Vulkan 1.4 on vanilla's device
│   │   ├── memory/                       # Buffers and images from VMA
│   │   ├── pipeline/                     # Compute and graphics pipelines, descriptors, SPIR-V
│   │   └── acceleration/                 # Acceleration structures and how they are built
│   ├── nrd/                              # NVIDIA NRD through Java's foreign function API
│   ├── fsr/                              # AMD FSR 4 the same way
│   ├── dlss/                             # NVIDIA NGX and DLSS the same way
│   ├── natives/                          # Where vendor libraries are found
│   ├── scene/                            # What rays meet: the TLAS
│   │   ├── section/                      # Terrain: BLASes, quads, materials, off-screen scheduler
│   │   ├── distant/                      # Distant terrain: Voxy storage, textured voxel faces and BLASes
│   │   ├── dynamic/                      # Entities and all else that vanilla submits each frame
│   │   ├── foliage/                      # Kinds of foliage, and how it waves
│   │   ├── light/                        # Emissive blocks and entities, light grid
│   │   └── material/                     # Materials and textures
│   └── render/                           # Renderer and its passes
│       ├── frame/                        # Images, uniforms, and camera of a frame
│       ├── environment/                  # Sky, air, weather, and noise
│       ├── lighting/                     # Radiance cache and denoisers
│       ├── post/                         # Exposure, edge smoothing, depth and outlines
│       ├── upscale/                      # Upscalers, one interface for all vendors
│       ├── framegen/                     # Frame generation the same way, presenting and pacing
│       ├── hdr/                          # Display mapping, HDR10 and scRGB presentation
│       ├── hand/                         # The player's hands as a layer over the picture
│       └── warp/                         # Frame warp
├── client/shaders/                       # Slang passes and modules, in folders by topic
└── gametest/java/.../gametest/               # SunflowerGameTest, a class per group of scenes & Benchmark
```

### `mixin/` — Vanilla Integration Points

Each lies in the package of the class that it changes, without the leading `net.minecraft` or `com.mojang`: `LevelRendererMixin` is in `mixin/client/renderer/`, `VulkanBackendMixin` in `mixin/renderpearl/backend/vulkan/`. Those with two targets (`CardinalLightingMixin`, `SectionMaterialsHolderMixin`) go by the first, and are named after what they do.

- **Device & backend setup**:
  - `PreferredGraphicsApiMixin` — returns only `VulkanBackend`.
  - `VulkanFeatureSetsMixin` — appends `RayTracingFeatures.SUNFLOWER_RT` to `requiredFeatureSets()` and `RayTracingFeatures.MEMORY_BUDGET` (`VK_EXT_memory_budget`), `FSR_4`, `FSR_4_ON_LINUX` on Linux, `FSR_4_FRAME_GENERATION`, `FSR_3`, and `DLSS` to `optionalFeatureSets()`.
  - `VulkanInstanceMixin` — creates the instance at Vulkan 1.4 instead of 1.2, and with the extensions that list a surface's HDR formats, see [HDR Output](#hdr-output-experimental).
  - `VulkanBackendMixin` — rejects devices without Vulkan 1.4 where vanilla rejects those without 1.2, and adds `VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT` (and `VMA_ALLOCATOR_CREATE_EXT_MEMORY_BUDGET_BIT` when supported) to `vmaCreateAllocator`.
  - `VulkanConstMixin` — adds `STORAGE_BUFFER | SHADER_DEVICE_ADDRESS | ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY` whenever vanilla creates a `VERTEX` buffer.
  - `FrontendGpuDeviceAccessor` — exposes the underlying `VulkanDevice`.
- **Scene capture & meshing**:
  - `RenderSectionMixin` / `SectionRenderDispatcherMixin` — notify `SectionBlasManager` when section meshes are uploaded, replaced, or released, and `LightGrid` when a section may have changed.
  - `LevelExtractorMixin` — invokes `SectionCompileScheduler` with the same `RenderRegionCache` after vanilla schedules visible sections so the two sets of jobs share neighbor snapshots, tags each entity render state with its entity id (`EntityRenderStateMixin` / `DynamicEntityTag`), and extracts shadow-only entities that vanilla culls. It skips precipitation column extraction when the traced picture has no weather pass or weather effects are off.
  - `EntityRendererMixin` — skips projected ground shadows only during extraction of traced world entities.
  - `SectionBufferBuilderPackMixin` — lends the worker a `GreedyMesher` with Minecraft's section buffers. Completed face maps own their words. The next section visits only the grids it touches and replaces oversized or unfinished scratch space.
  - `SectionCompilerMixin` — disables vanilla AO while ray tracing is enabled and takes a `SectionMaterialRecorder` along through each section, see [Materials](#materials). It only watches calls, because Fabric's renderer API redirects them.
  - `CardinalLightingMixin` — sets cardinal lighting to `1.0`.
  - `SectionMaterialsHolderMixin` / `CompiledSectionMeshMixin` — transfer the material IDs and joined-face maps from the compiler results to the mesh. When vanilla installs the mesh, `SectionGeometry` takes them for the pending build. The installed mesh retains no copy.
  - `UberGpuBufferMixin` — sizes each terrain heap when it grows. A layer too large for the usual step gets vanilla's full heap.
  - `BufferBuilderAccessor`, `TextureBindingAccessor`, `BlockEntityRenderStateAccessor` — open up the vertices of a section and what `DynamicMaterials` needs to know about textures and block entities.
  - `QuadParticleFeatureRendererMixin` — skips the model-view copy and transform request during traced frames when vanilla has no particle group to draw.
  - `WaterDropParticleMixin` / `DripParticleMixin` — put splashes and dripping water into `DynamicMaterials.WATER_DROPS`, a layer of their own. Its geometry has `FLAG_WATER_DROP`, and `layerTexel` gives it the color and light of the rain in `weather.slang` instead of its texture's.
  - `SingleQuadParticleMixin` / `QuadParticleRenderStateMixin` — keep the particle behind each quad through extraction and clear the list with the render state.
  - `ClientPacketListenerMixin` — hands explosions to `EntityLights`.
  - `LevelRendererMixin` — swaps the collector of `submitFeatures` for a `DynamicCaptureCollector` and marks where each entity and block entity begins and ends.
  - `RenderTypeAccessor`, `RenderSetupAccessor`, `FlameFeatureRendererInvoker`, `LeashFeatureRendererInvoker` — open up what `DynamicMaterials` and the collector need to know about vanilla's feature rendering.
- **Render bypass, UI & camera**:
  - `LevelRendererMixin` — skips vanilla sky, terrain, clouds, and weather draws while `SunflowerRenderer.isActive()`, and the block outline if a style replaces it. It skips preparing the weather mesh and scheduling terrain resorts. Panorama capture still has the initial translucent sort.
  - `ChunkSectionsToRenderMixin` — skips terrain uniform, sampler and pipeline binding inside the empty groups. Fabric still receives the section list and its callbacks around both groups.
  - `GameRendererMixin` — captures the active projection matrix (including view bobbing and FOV) for ray generation and reverse-Z depth reconstruction, submits the player's [hands](#hands) to the scene, and tells the renderer where the world ends and vanilla's `render3dHud` begins.
  - `CameraMixin` — widens the frustum that vanilla culls by, for the margin and lead of the frame warp.
  - `VulkanCommandEncoderMixin`, `VulkanTransientMemoryMixin` — submit what vanilla's encoder has recorded so far in the middle of a frame, see [Frame Warp](#frame-warp).
  - `MouseHandlerAccessor` — opens up the mouse movement that vanilla hasn't applied yet.
  - `VulkanGpuSurfaceMixin`, `VulkanQueueSubmissionMixin` — let `FramePresenter` show a second swapchain image per frame and keep vanilla's submissions off the queue while the pacer presents, see [Frame Generation](#frame-generation). `GameRendererMixin` also says when the world is drawn in full, before `render3dHud` and before the GUI.
  - `VulkanGpuSurfaceMixin`, `HudMixin` — give vanilla's swapchain an HDR format, show what `HdrOutput` makes of the main target, and pass it the world border warning, see [HDR Output](#hdr-output-experimental).
  - `VideoSettingsScreenMixin` — adds a "Sunflower Settings..." button at the top of vanilla's Video Settings screen.
  - `LoadingOverlayMixin` — lets the bar of Minecraft's loading screen count the shaders that compile at startup and has a line under it say how many are done, see [`loading/`](#loading--shader-preparation).
  - `DebugEntrySystemSpecsMixin` — appends the enabled Sunflower diagnostic sections directly under the GPU driver line in F3 (`DebugEntrySystemSpecs`).

### `config/` — Settings & Persistence

- `SunflowerConfig` — YACL `ConfigClassHandler` writing commented JSON5 to `config/sunflower.json5`.
- `SunflowerConfigScreen` — groups the 84 options into seven YACL tabs. Availability follows live settings. `SettingsProfiles` checks profile values against the same controls before applying changes through their pending values. The renderer toggle takes effect at Save.
- `DebugView` — which internal image to show instead of the finished frame, mirrored by `DebugView` in `frame.slang`. The last one, `HDR_BRIGHTNESS`, shows the finished picture instead and has no place there (`bufferView`).
- `SelectionOutlineStyle` — how the outline of the targeted block looks.
- `SunflowerModMenu` — optional `ModMenuApi` entrypoint (`compileOnly` dependency).

### `loading/` — Shader Preparation

- `ShaderPreparation` — a reload listener after vanilla's fonts and languages that holds Minecraft's loading screen until the pipelines that the renderer starts with are compiled. They compile on workers from `CLIENT_STARTED` on, beside vanilla's loading, so the screen only waits where they take longer. The listener waits after its barrier, so that every listener before it, the fonts among them, has finished meanwhile and the line "Sunflower: preparing shaders 12 / 38" can be written under the bar. While it waits, the bar shows whichever of vanilla's loading and the compiles is further behind. Later reloads don't wait. The renderer hands it `ctx.pipelines` as it starts.

### `vulkan/` — Vulkan 1.4 Layer

- `SunflowerVulkanContext` — wraps vanilla's `VulkanDevice`, queries `VkPhysicalDeviceAccelerationStructurePropertiesKHR` (scratch alignment), creates descriptor set and pipeline layouts, executes transient command buffers, and routes deferred destruction through `VulkanCommandEncoder.queueForDestroy`. Owns the profiler, the pipeline cache and the linear sampler that all passes share, and closes them last.
- `RayTracingFeatures` — the device extensions and features the game can't start without, and the optional memory budget.
- `Barriers` — the memory barriers within a frame, each named after the work it keeps apart, and those around a vendor's commands (`aroundVendorCommands`).
- `EarlySubmit` — submits the frame so far, signaling its own timeline semaphore each time. Only the late latch waits for it.
- `SunflowerBuffer`, `SunflowerImage`, `AccelerationStructure`, `AccelerationScratchBuffer` — VMA-backed GPU resources (`AutoCloseable`, deferred destruction).
- `ImageSlot` — the place of an image that comes and goes with a setting or the size of the screen. `fit` makes the image anew when its size has changed, and `release` empties the slot.
- `FrameBuffers` — a buffer that the CPU writes every frame, one for each frame in flight.
- `MappedBuffers` — counts the bytes of the buffers that the CPU writes or reads by the memory type VMA gave each one, so that F3 can tell whether they take video memory (drivers that let the CPU reach it) or system memory. `ctx.mappedBuffers`.
- `BlasBatch` — collects BLAS builds and refits with their scratch memory to record them in one call, for terrain, foliage, and dynamic geometry.
- `BlasCompactor` — queries the compacted sizes of built BLASes, polls them in later frames without waiting and copies only those that shrink. Each batch has a query pool of its own, destroyed once its frame retires. Its owner implements `BlasCompactor.Target` to take the copy in place of the original, for vanilla's sections and distant terrain.
- `Std140Writer` — writes uniform buffers one member after the other, aligned as Slang has them.
- `ComputePipeline` — a compute shader with two descriptor sets. Set 0 is shared between pipelines, set 1 is each one's own. One made `withPushConstants` takes those as well. A `standalone` one has only its own and push constants, for passes that also run without a world.
- `DescriptorSets` — `FRAMES_IN_FLIGHT` (`2`) sets from a pool, with partially bound arrays. Only set 0 uses them.
- `PassDescriptors` — the images and buffers that only one pipeline uses, pushed into the command buffer at each dispatch or draw from persistent native writes.
- `ShaderCode` — SPIR-V while pipelines are created from it, without a shader module.
- `ShaderPipelines` — every pipeline made from one of our shaders, with the SPIR-V it was made from (`-Dsunflower.shaderDir` before the classpath). A pipeline starts compiling on a worker of the common pool when it is registered, and its first use waits for it; `compiled()` is done once all that have started are, which `ShaderPreparation` waits for. `F10` has a worker read the files again and compile those that have changed against the layouts that exist, and `poll` swaps all of them in between two frames, or none if one failed. The replaced pipelines are destroyed once no frame in flight uses them. Closing a pipeline waits for the worker. A pipeline can also be left to the first frame that needs it (`ComputePipeline.onFirstUse` and `standalone`): those of frame generation and of HDR output. `ctx.pipelines`.
- `PipelineCache` — the Vulkan pipeline cache that all of these and NRD's pipelines are created with, kept in `.cache/sunflower` of the game directory between runs, in a file per GPU, driver version and cache UUID. Vulkan's header and a CRC32C are checked before a file is taken, and it is written beside the old one and moved over it. It also sums up how long pipelines take to create over all threads, for a line in the log once the startup compiles are done, with each pipeline's time at debug level. Game tests keep theirs in `build/pipeline-cache`, as their game directory is emptied before every run. `ctx.pipelineCache`.
- `AddressComputePipeline` — a compute shader that gets all its buffers as addresses in push constants (`waving_update_pass.slang`).
- `GraphicsPipeline` — draws triangles that the shader makes up into vanilla's main target, for `HdrOutput.show`, `SelectionOutlinePass`, and `HandLayerPass`.
- `GpuProfiler` — records timestamps while the F3 timings are on in the settings or `-Psunflower.profile` is set, whether or not F3 is open. The HUD and display encoding belong to the gap before frame generation. Every mark names its `Section` (geometry, lighting, denoising, upscaling, post, generation, and the gaps between submissions), and `timings()` gives the mean of 16 frames per section as numbers, which `RendererStats` turns into lines. Logging reports individual passes over 120 frames independently.

### `fsr/` — AMD FSR 4 and FSR 3.1

- `FfxApi` — loads one library that answers AMD's FSR API and calls `ffxCreateContext`, `ffxConfigure`, `ffxQuery`, `ffxDispatch`, and `ffxDestroyContext`. Each effect of FSR 4 is a library of its own with these entry points; FSR 3.1 for Linux has both in one. `versionId` picks the version of a generation (`FsrVersion`) that a library has for the device. Its byte offsets, and those of the two classes below, are those of the FidelityFX SDK 2.4 headers.
- `FsrLibrary` — the upscaler: FSR 4 from `amd_fidelityfx_upscaler_vk.so`, FSR 3.1 from `amd_fidelityfx_vk.so`, and both from `amd_fidelityfx_upscaler_vk.dll` on Windows.
- `FsrFrameGenerationLibrary` — frame generation: FSR 4 from `amd_fidelityfx_framegeneration_vk.so`, FSR 3.1 from the upscaler's `amd_fidelityfx_vk.so`, and both from `amd_fidelityfx_framegeneration_vk.dll` on Windows.

### `dlss/` — NVIDIA NGX and DLSS

- `NgxLibrary` — loads NGX (`libnvsdk_ngx.so` or `nvsdk_ngx.dll`) and calls its Vulkan functions. Its byte offsets are those of the DLSS SDK 310.9.16 headers, checked with clang for Linux and Windows, where only `wchar_t` differs (4 and 2 bytes).
- `NgxParameters` — one of NGX's maps of named values, which is how every feature is set up and fed.
- `Ngx` — NGX on the game's device, shared by both features: initialisation, the driver's answer whether a feature can run, logging, and shutdown.
- `NgxFeature` — the two features and the names the driver files them under.
- `DlssLibrary` — DLSS Super Resolution: its sizes per mode, and creating, evaluating, and releasing it.
- `DlssFrameGenerationLibrary` — DLSS Frame Generation the same way.

### `natives/` — vendor libraries

- `NativeLibrary` — where a vendor's library is looked for: as the file for this system in the folder that `-Dsunflower.natives` or `SUNFLOWER_NATIVES` names, and without either in the game's folder `sunflower/natives`.
- `BundledNatives` — unpacks the libraries that a jar built for one system carries under `natives/<system>` into the game's folder, once per build of them (their `version` file), when the client starts.

All libraries come from `nix/natives.nix`, which makes one folder per system (`-A linux`, `-A windows`, both built on Linux): NRD (`nix/nrd.nix`, cross-compiled with MinGW for Windows), FSR 4 (`nix/linux/fsr4up.nix`, `nix/linux/fsr4fg.nix`, and AMD's own DLLs for Windows, `nix/windows/fsr.nix`), FSR 3.1 (`nix/linux/fsr3.nix`; in AMD's DLLs on Windows), and NGX with DLSS (`nix/linux/ngx.nix`, `nix/windows/ngx.nix`, both from `nix/dlss-sdk.nix`). Recipes for one system are in its folder, and what serves both is in `nix/` itself. It reads the names of the functions that the Java of `nrd/`, `fsr/`, and `dlss/` looks up (`findOrThrow`, `bind(symbols, …)`) and fails unless the library exports each. `shell.nix` sets `SUNFLOWER_NATIVES` to the folder for Linux, which `build.gradle` hands to the dev runs. `./gradlew linuxJar windowsJar` packs the mod with a folder into `build/libs/sunflower-<version>-<system>.jar`, and `./gradlew runLinuxJar` runs that jar in a game folder of its own, `build/run/jar`, as a player would have it.
- `Choices` — the vendors' ways of doing one thing that a setting chooses between: loads each on first selection or explicit compatibility check, and gives it up for the session once the machine can't run it or it has failed.

### `nrd/` — NVIDIA Real-time Denoisers

Knows NRD and Vulkan, but nothing about the renderer.

- `NrdLibrary` — loads `libNRD.so` or `NRD.dll` and calls its C functions. Checks version, encodings, and register spaces against those of `nix/nrd.nix`. Without the library, the renderer logs an error and shows the noisy light.
- `NrdInstance` — one denoiser: which pipelines and images it needs, and which dispatches a frame takes.
- `NrdDenoiser` — creates those pipelines and images, and records the dispatches.
- `NrdFrame`, `NrdRelaxSettings`, `NrdSigmaSettings` — write NRD's `CommonSettings`, `RelaxSettings` and `SigmaSettings` byte by byte. `NrdSettings` stands for the settings of any denoiser.
- `NrdMethod`, `NrdResource` — NRD's numbers for the denoisers and images in use.

### `scene/` — Geometry & Acceleration Structures

- `SectionGeometry` — extracts per-layer vertex buffer device addresses and offsets directly from vanilla's `CompiledSectionMesh` (`DefaultVertexFormat.BLOCK`, 28 bytes/vertex: `float3 pos`, `RGBA8 tint`, `float2 uv`, `2×int16 light`, whose upper bytes hold what `vertex_light_word.slang` describes).
- `GreedyMesher`, `GreedyMeshBuilder`, `GreedyMesh` — greedy meshing of the solid and the translucent layer (`GreedyMesh.LAYERS`), of which a BLAS has one at most. `SectionMaterialRecorder` runs the mesher on the mesh worker after `FoliageMesher`, on the still quads only. It puts every face that is as wide as a block (an exact unit square whose corners are on the block grid along two axes) into the grid of its plane and winding, and puts rectangles that span a block along only one axis into rows. A row has one plane and the exact endpoints of its other edge, in winding order. Slopes and faces shorter than a block along both axes stay separate. The plane may lie anywhere along the third axis, as the top of a slab, a path or still water does: such planes have grids of their own behind the 17 planes of each of the six windings. The builder, which distant terrain shares, joins the faces of a grid of up to 16 by 16 cells into rectangles that grow along a row and then by whole rows. Faces that lie in each other stay separate. A layer that saves fewer than eight quads or less than an eighth of its quads keeps the shared indices. The `GreedyMesh` stays with the mesh's `SectionMaterials` and is two things: the indices of each rectangle's four outside corners among vanilla's vertices, which only the build reads, and the face map, which follows the material IDs in the device-local `SectionMaterialBuffer`. A full-detail layer whose quads share a material needs no IDs in the buffer. A BLAS with neither IDs nor a face map needs no material buffer. The map has a word per BLAS quad, which names vanilla's quad for a face that stands alone or holds a rectangle's size and where its cells begin, and a word per cell with the vertex at the lower corner of its face. `GreedyQuad` in `greedy_mesh.slang` mirrors it. `originalFace` in `ray_traversal.slang` takes a hit that will be shaded to the cell it lies in, turns it to the order of vanilla's vertices and returns vanilla's triangle and barycentric coordinates, so that textures, tints, light and materials are those of each block. `traverse` does the same for the surfaces that it asks an `IHitFilter` about. Rays that only ask whether something is in the way skip the map for what stopped them.
- `QuadIndexBuffer` — shared GPU index buffers (`0, 1, 2, 2, 3, 0` per quad) for layers without joined faces. Its `Format` writes both these indices and those of `GreedyMesh`. Up to 65,536 source vertices per layer use 16-bit indices. Larger layers use 32-bit indices even when joining leaves few triangles.
- `TerrainStaging` — when the dispatcher starts with tracing enabled, its workers append vertices and indices directly to mapped pages under the upload lock. The uploader groups nonoverlapping copies by terrain heap and flushes before a reused slice would overlap. The command buffer is ordered after earlier users of the heaps and before the next use. RenderPearl's destruction queue returns each page to the pool after the submission completes. The dispatcher owns the staging buffer across renderer toggles.
- `SectionUpload` — the host-visible pages for full-detail sections, distant meshes and the light grid. Each frame slot keeps two ordinary pages and retires overflow after use. The two terrain batches share build scratch across a build barrier. BLAS builds read the indices of joined faces directly from the same pages.
- `SectionBlasManager` consumes mesh upload and release events, builds still, waving and translucent BLASes with `ALLOW_COMPACTION`, and compacts them through `BlasCompactor`. A dense list gives each BLAS a stable index. Removing one moves the last entry into the free slot. Compaction follows the entry across moves and skips it after release. Completed copies replace the original BLAS by deferred destruction.
- `SectionCoverage` — the positions of sections in the TLAS and the ones that arrive or leave in this frame. All BLASes of one mesh count together. Replacements at the same position cancel out and compaction leaves the positions alone.

Distant terrain (`scene/distant/`) is optional and needs Voxy's storage companion:

- `DistantTerrain` — what the renderer talks to. Opens the Voxy world of the player's dimension, mods' dimensions included, while the setting is on, closes it when the level changes or the setting goes off, and says why it can't run (`whyNot`, `status`). Its single worker thread is the only one that reads Voxy, and a second one makes the contents of the meshes. `renderDistanceBlocks` is how far fog keeps away: as far as the meshes reach, up to the radius, and at least vanilla's render distance.
- `VoxyWorld` — owns a Voxy client storage instance and a reference to its world engine. It copies lit chunk sections into Voxy, four columns per frame, also the ring that vanilla keeps without compiling it, and hands departing chunks to Voxy's ingest service. Voxy's workers flag changed columns at each voxel width. The render thread rereads the tiles whose interiors or border strips sample those columns.
- `VoxyMesher` and `VoxyGrid` — the worker copies a tile and a row across each edge, using the adjacent tile's voxel size. It releases Voxy's section references before producing faces. Each column records both its highest voxel and the ground beneath leaves, logs and water. The shallow surface layer and adjacent cliff faces follow the ground. Below it, a dimension with sky light keeps only the faces that sky light reaches, such as the ground under overhangs, bridges and floating islands; one without (the Nether, the End) keeps every exposed face of the column. Water cells that straddle sea level share the same surface height. The coarser tile divides its edge faces to match the finer grid. Faces hide each other as vanilla's `Block.shouldRenderFace` decides, and between two of the same block that fill their voxels. The faces of glass carry which voxels around them in the plane of the face are the same block. `DistantTints` gives each face the colour that the block's own tint sources, as vanilla registers them, pick for a world of air in the voxel's biome, as Voxy's renderer does. All exposed pieces of one voxel share its tint. `DistantSurface` stores layout, color with light, heights and block states in parallel arrays. The worker reuses the complete surface on an identical read. Split tiles compare lists of face indices by value to retain unchanged section meshes.
- `DistantShape` — what a block state is from afar, measured once per state and resource reload from its model and collision shape: a box across the voxel as high as the model reaches, with the sides that the model's quads cover by at least three quarters. Stairs are cubes, slabs half of one, glass, panes and walls are walls; blocks without collision (plants, torches, cobwebs) and those that cover too little (fences, chains) are left out. Fluids are drawn as their fluid.
- `DistantRange` — the offsets of the 64×64-block `DistantTile`s around the camera's tile, nearest first, with the voxel widths of each tile and its four neighbours. The offsets and widths stay the same until the radius changes. Voxels start at one block and double in size at 256, 512, 1024 and 2048 blocks.
- `DistantTiles` — the tiles in reach in one world, with up to 32 pending reads and 8 tiles being meshed or waiting for upload. The reader compares the faces with the previous read. Only tiles with faces take part in building and picking visible meshes. A move to another tile or a change of radius recounts full-detail positions. Between moves only the changes from `SectionCoverage` count. The visible list carries its geometry record count for the TLAS.
- `DistantTiles.Meshing` — the replacement meshes for one tile, from the worker's result to the last BLAS build. The mesh worker splits tiles into 16×16×16 sections one chunk ahead of vanilla's view square. A tile beyond that strip returns to whole meshes once its last full-detail section leaves. Split tiles keep the meshes of sections with identical faces. The render thread builds up to 48 distant BLASes from up to 4 MiB of upload data and finishes up to four tiles per frame. The first mesh can exceed the byte limit. Old meshes stay until the whole replacement is ready. If full detail reaches a whole mesh first, the render thread finishes the split immediately outside those limits. Only sections without a full-detail BLAS enter the TLAS as distant terrain. A resource reload drops pending work and rebuilds the meshes with the new models and atlas coordinates.
- `DistantMeshBuffers` — the heap pages of one world's pending meshes. Both meshers reuse their own lists of faces per section. Vertices and material IDs occupy one sequence of pages, build indices another. Each full page holds whole quads of either index width and the last page ends at its exact byte count. The render thread copies the face map directly from `GreedyMesh` between the two sequences in the frame's upload buffer, then returns the pages to the shared pool.
- `DistantGreedyMesher` — sorts the faces of one layer of a distant BLAS into the grids of `GreedyMeshBuilder`, by direction, plane and voxel width, so that the finer pieces along a tile's border stay among themselves. Each `DistantMesher` has one of its own, as its scratch space serves one mesh after the other, and runs it once `DistantMaterials` has given the faces their render layers. Each grid follows the vertex order of `DistantMesher.write`. Short sides join in rows with the same top and bottom. Tops and bottoms join at any height. Whole tiles and the sections at the handoff get the same face map as full-detail terrain.
- `DistantMesher`, `DistantGeometry`, `DistantMeshBuilder` and `DistantMaterials` — take each side's sprite, render layer and tint flag from the largest quad of the block's model that faces that way, its `SurfaceMaterial` from `MaterialClassifier`, its glass or water tag from `TranslucentBlock` and its leaf shading from `FoliageClassifier`, as the full-detail sections have them, and write quads in the section vertex format into a `DistantGeometry` on the mesh worker. `DistantMaterials` caches the sides of each block state for both threads. On the render thread `DistantMeshBuilder` copies the contents into the frame's `SectionUpload` pages and from there into device-local memory before the build. Each tile, or section at the handoff, has one `DistantMesh` for solid and cutout faces and one for translucent faces, each a BLAS with one geometry per layer like `SectionBlas`, compacted through `BlasCompactor`. The 16-bit `SurfaceMaterial` of every quad follows the vertices in the same buffer, as `loadMaterial` reads it. The face map of the solid or the translucent layer follows the IDs. The build reads the indices of joined faces from the end of the mesh's slice of the page, behind what is copied to device-local memory. Both meshes use the tile origin. Solid and cutout faces use mask `1`, translucent ones mask `2`.
- `TlasBuilder` — double-buffered (`FRAMES_IN_FLIGHT = 2`) camera-relative TLAS and `GeometryRecord` storage buffer (64 bytes per record with addresses of current and previous vertices, origin, first vertex, layer, texture, `GeometryFlags`, a material ID or the address of the per-quad material buffer, and the optional face map address). Uses instance mask `1` for opaque, `2` for translucent, `4` for shadow-only, and `8` and `16` for the player's hands and what is see-through in them; camera rays use `1 | 2`, those of `hand_pass.slang` `8` and `16`, and shadow rays `1 | 2 | 4`. Foliage that waves has an instance for its refitted BLAS, and its resting one has mask `0` meanwhile.
- Each in-flight slot caches the resting BLAS, motion mask, block origin and layer count by index. The block coordinates stay integral until the camera is subtracted. Only a section replacement, a foliage revision or a previously moving section needs a lookup of the moving BLAS. `TlasBuilder` rewrites changed instances and their records, updates only camera-relative translations on unchanged instances when the eye moves, and appends refitted foliage and dynamic geometry. Distant instances grow backwards from the start of the terrain range. The build starts at the first occupied instance. Each section instance reserves one 64-byte record per possible chunk layer. Only the BLAS's actual geometry indices address them. Distant records pack against the far end of the record buffer, independent of the number of nearby sections. The GPU still builds the TLAS every frame, with scratch sized for the slot's capacity. Unchanged camera and terrain and foliage revisions let the slot skip the scan, and an unchanged camera and `DistantTerrain.revision` skip the distant meshes unless either range runs out of space.
- `SectionMaterialRecorder`, `SectionMaterials`, `OverlayMesher`, `FoliageMesher`, `TranslucentMaterials`, `TranslucentBlock`, `SectionMaterialBuffer`, `MaterialClassifier`, `SurfaceMaterial` — see [Materials](#materials). `TranslucentBlock.of` knows glass and ice by the conventional tags that mods use, and by vanilla's blocks where a server sends no such tags.
- `FoliageClassifier`, `FoliageType` — which blocks are foliage, how they take light, and how they wave.
- `WavingFoliage`, `FoliageWind` — initialize each moving buffer from the resting vertices once, then rewrite XYZ and refit the BLAS. A stationary camera reuses its selection after startup and hysteresis settle, until the terrain changes. Up to 262,144 quads within 48 blocks move. A quad is not flat once the wind has moved its corners, so `FoliageMesher` lets quads with the same corners split along the same diagonal. Otherwise the two sides of a plant come apart in the middle and rays from one hit the other.
- `EntityLights` — the lights of burning and glowing entities, items on the ground and in hands, and explosions.
- `BlockEmitters` — color, range, position, and size of the light of each block state, and the color of its glow in the air.
- `LightGrid`, `LightGridBuilder` — see [Emissive Lights](#emissive-lights). The buffer's layout is mirrored in `light_grid.slang`.
- `TextureTable` — the frame's bindless `textures[]` array. The list follows submission order. Only a change of view or sampler object rewrites a descriptor and advances the revision. Unused slots drop their references before the next capture.
- `EntityExtraction` — follows vanilla's entity loop before culling. A visible entity uses vanilla's state and a skipped one may need a shadow-only state. Both feed `EntityLights` with the partial tick for that entity.
- `DynamicScene` — owns the capture. Groups vertices into objects keyed by entity id or block position and works out their previous positions: copied from last frame where the vertex count is unchanged, otherwise moved rigidly with the object.
- `ParticleMotion` — remembers a particle's vertices by their range in one traced mesh. Its `Batch` matches them in vanilla's order within each layer, even as other particles appear and disappear. Only the immediately preceding mesh and the same number of quads qualify. Each run takes its previous positions once, from that mesh or from the frame's camera offset. A layer with unmatched particle identities takes the camera offset for all its vertices.
- `DynamicCaptureCollector` — a `SubmitNodeCollector` that turns submissions into triangles right away and forwards text, outlines, cracks, and gizmos to vanilla's collector. Overrides Fabric's mesh variants too, which all block models take. Layers that vanilla draws over each other in one plane are lifted 0.5 mm apart.
- `DynamicMaterials` / `DynamicMaterial` — translate a `RenderType` or particle layer into texture slot, layer, and `FLAG_*` bits (`GeometryFlags`).
- `DynamicVertexConsumer` and `DynamicMesh` expand quads, strips and fans into an unindexed triangle list with 32 bytes per vertex. The interleaved vertices hold the current positions. Only positions outside the hands survive into the next capture, including hidden casters that may come into view. Hands and shadow-only geometry skip motion reconstruction and upload.
- `DynamicBlasBuilder` — per frame in flight, uploads the mesh sorted into `(mask, texture, layer, flags)` buckets and builds one BLAS per mask with `PREFER_FAST_BUILD`, one geometry per bucket. Unlit geometry lives under the translucent mask so that it casts no shadow. Dynamic instances disable facing culling; the shader culls one-sided candidates by flag.
- `SectionCompileScheduler` — walks chunk columns around the camera nearest-first (radius capped at 16, budgeted at 32 sections/frame and 128 total queued) to compile dirty off-screen sections.

### `render/` — Frame & Passes

- `SunflowerRenderer` — records the frame in order and owns everything that lives as long as the client.
- `FrameTargets` — the images described under [G-Buffer](#g-buffer).
- `Atmosphere` — the parts of `Frame` about the sky and the air: dimension, sun and light direction, weather, moon phase, biome, the medium around the camera, End flashes, and blindness. Uses `SmoothedValue` for values that follow their target gradually and `LightshaftSense` for how strong the lightshafts are. `beginFrame` moves all of them on before `FrameUniforms` writes any. `resetHistory`, a new world, and teleports over 32 blocks make all of it jump.
- `FrameUniforms` — the `Frame` uniform buffer (668 bytes) and the previous frame's view. Settings and states that are on or off share one word, whose bits are `Feature` in `frame.slang`. Returns a `FrameView` with what the CPU side of later passes needs.
- `FrameView`, `PictureSettings` — what the CPU decides about a frame, as values that don't change afterwards. `PictureSettings` holds the sizes, upscaling, the warp and the debug view, which `SunflowerRenderer.beginPicture` works out first. The images, the denoisers and the screen-space history all follow from the two.
- `CameraView` — one frame's camera: matrices, eye, and forward axis for the shaders, and the view and projection apart for NRD.
- `SceneEffects` — the uniform buffer for portals, the enchantment glint, and the lights of entities (64 bytes and 32 for each of 31 lights).
- `WeatherColumns` — where rain and snow fall around the camera, as vanilla has worked it out, for `weather.slang`.
- `NoiseTexture` — Complementary's noise and wave images with a repeating, linear sampler. The CPU writes them straight into the image.
- `SceneBindings` — descriptor set 0, shared by all passes. Each idle slot refreshes replaced resources and writes the texture array only when its revision changes. In order: `Frame`, TLAS, geometry records, textures, light grid, noise, waves, `REFRACTION`, `SceneEffects`, `SkyPalette`, and the keys, sums and cells of the radiance cache.
- `RadianceCache` — the buffers of the [radiance cache](#radiance-cache), and the pass that brings it up to date.
- `ScreenPass` — a shader that looks along the camera ray of every pixel. `ScreenPass.Shader` lists all eighteen with the images they read, also from last frame, and write, in the order of their bindings.
- `FrameDenoisers` — RELAX and SIGMA, see [Denoising](#denoising) and [Soft Sun Shadows](#soft-sun-shadows). Each has its own history, and only exists while its setting is on.
- `TemporalAntiAliasingPass` — see [Temporal Anti-Aliasing](#temporal-anti-aliasing).
- `Upscaler`, `Upscaling`, `FsrUpscaling`, `DlssUpscaling` (`upscale/`) — see [Upscaling](#upscaling).
- `CompositePass` — lights the scene, and also needs the denoised light, the previous frame's light, and the weather. For a debug view of noisy light (`DebugView.showsNoisyLight`) it binds the traced targets in place of the denoisers' outputs.
- `PostProcessPass`, `EyeAdaptation`, `Bloom` — see [Post-Processing](#post-processing).
- `FrameWarp`, `LateLatch`, `TurnPredictor`, `CameraTurn`, `FrameWarpPass` — see [Frame Warp](#frame-warp). `TracedPicture` is the exposed HDR picture with its depth and the view it was seen from.
- `FrameGenerator`, `FrameGeneration`, `FsrFrameGeneration`, `DlssFrameGeneration`, `GenerationInputsPass`, `FramePresenter`, `FramePacer` (`framegen/`) — see [Frame Generation](#frame-generation).
- `HdrDisplay`, `HdrOutput` (`hdr/`) — see [HDR Output](#hdr-output-experimental).
- `HandLayerPass` (`hand/`) — see [Hands](#hands).
- `SelectionOutlinePass` — draws the outline of the targeted block in the styles that vanilla's lines can't show.
- `RenderPasses` — all passes, made once. `F10` leaves them and their descriptors and images as they are, and only replaces pipelines (`ShaderPipelines`).
- `DeviceReport` takes an explicit render-thread snapshot from `FrameStatus`, `RendererStats` and the vendor loaders. NRD and FSR versions come from their libraries. The platform package records its DLSS SDK release in `dlss-sdk-version`. Frame generation is reported after a successful dispatch, separately from swapchain support and measured presents.
- `RendererStats` — caches a snapshot for F3 for 250 ms and writes its lines: the overview, the GPU times, the scene, and Sunflower's VRAM with the mapped buffers last, each as a group after an empty line. `FrameStatus` records actual dimensions and processing, and `FrameStatusTracker` measures the intervals between traced frames that have the same setup. Distant terrain contributes the triangles of visible meshes after joining faces. Its memory includes the build scratch and the vertices, materials, face maps and BLASes of all resident meshes, including those covered by full detail and replacements under construction. The memory section's setting keeps the radiance cache census running (8 MiB of keys copied every 240 frames and counted on the CPU 16 frames later), also while F3 is closed.

### `shaders/` — Slang Pipeline

`build.gradle` compiles every `.slang` and `.hlsl` file containing a `[shader("compute"|"vertex"|"fragment")]` attribute into `build/generated/shaders/assets/sunflower/shaders/*.spv` (SPIR-V 1.5, column-major matrices, `spvRayQueryKHR` + `sm_6_0` for non-uniform indexing and wave operations, `-O2`). NVIDIA's shader headers (`#include <Rtxdi/…>` and `<Sharc/…>`) come from `nix/rtx-shaders.nix`, whose folder `shell.nix` names in `SUNFLOWER_RTX_SHADERS`. They aren't in the repository because of their licence, which every jar carries under `licenses`. The compiler's dependency files track transitive imports in `build/shader-dependencies.json`. Gradle checks their content hashes, the compiler version and options and the version of NVIDIA's headers, then compiles up to four changed modules at a time. F10 keeps the last successful binaries on a compile failure. After all workers succeed, each rebuilt module replaces its file atomically and obsolete entry points are removed.

Passes (compute, `8×8` workgroups unless noted):

- `waving_update_pass.slang` — moves the foliage near the camera in the wind.
- `sky_palette_pass.slang` — works out the colors of this moment, see [Sky](#sky). A single thread.
- `wireframe_pass.slang` — for `DebugView.WIREFRAME`, in place of every pass up to the composite: traces the nearest triangle of each pixel and writes it into `DEBUG` and `DEPTH`. The corners of a joined face are those of its rectangle (`GreedyQuad.corners`), under which the texture is that of each block. Lines are as wide in pixels at any distance. The pipeline compiles on first use. It skips the sky palette, scene effect and weather uploads. Section light updates keep draining so a long session cannot build up a queue. The frame after this view starts its light history over.
- `gbuffer_pass.slang`, `gbuffer_dry_pass.slang` — trace the camera ray, refract it at water, and write the G-buffer. Both are `writeGBuffer` of `geometry/gbuffer.slang`, which takes whether rain may leave puddles as a parameter that is known when it compiles. With the rays that look for a roof above wet ground it needs 120 vector registers on an RX 9060 XT and without them 96, so 12 or 16 waves fit a SIMD, and the dry one is 8 % faster. `FrameUniforms` picks the dry one while there is no rain to speak of, puddles are turned off, or outside the Overworld (`FrameView.rainPuddles`).
- `sun_shadow_pass.slang` — rebuilds each lit surface's position from `viewZ` and traces one shadow ray to a point of the light's disc, tinted by water and glass, see [Soft Sun Shadows](#soft-sun-shadows).
- `translucency_pass.slang` — see [Translucency](#translucency).
- `restir_di_temporal_pass.slang`, `restir_di_spatial_pass.slang` — pick an emitter for each surface and light it, see [Emissive Lights](#emissive-lights).
- `light_change_pass.slang`, `light_confidence_pass.slang` — find out where that light has changed, see [Light Changes](#light-changes).
- `history_tolerance_pass.slang` — finds the edges at which the denoiser may keep the past of another surface, see [Denoising](#denoising).
- `gi_diffuse_pass.slang`, `gi_specular_pass.slang` — see [Indirect Light](#indirect-light).
- `restir_pt_initial_pass.hlsl`, `restir_pt_temporal_pass.hlsl`, `restir_pt_spatial_pass.hlsl` — see [ReSTIR PT](#restir-pt).
- `radiance_cache_update_pass.slang`, `radiance_cache_resolve_pass.slang` — see [Radiance Cache](#radiance-cache).
- `translucent_light_pass.slang` — finds light on water and glass for the same cache, see [Translucency](#translucency).
- `air_reach_pass.slang`, `air_light_pass.slang` — find the light in the air before the camera, and `volumetric_pass.slang` marches through that at half resolution, see [Fog and Volumetrics](#fog-and-volumetrics).
- `camera_clouds_pass.slang` — marches through the clouds before each pixel and averages that over time, see [Clouds](#clouds). Traces nothing.
- `composite_pass.slang` — lights the G-buffer, puts everything in the air and all translucent surfaces over it, and draws the buffer views in `debugColor` using images that the pass already binds. Wireframe has its own pass. Traces nothing.
- `taa_pass.slang` — see [Temporal Anti-Aliasing](#temporal-anti-aliasing).
- `eye_adaptation_pass.slang`, `bloom_extract_pass.slang`, `bloom_downsample_pass.slang`, `bloom_upsample_pass.slang`, `post_expose_pass.slang`, `fxaa_pass.slang` — see [Post-Processing](#post-processing).
- `frame_warp_pass.slang` — turns the exposed HDR picture, see [Frame Warp](#frame-warp).
- `generation_world_pass.slang` — see [Frame Generation](#frame-generation).
- `post_final_pass.slang`, `hdr_present_pass.slang` — see [HDR Output](#hdr-output-experimental). Their only descriptor set is their own, with push constants in place of `Frame`.
- `hand_light_pass.slang`, `hand_pass.slang`, `hand_glow_source_pass.slang`, `hand_glow_pass.slang` — see [Hands](#hands).

Graphics: `picture_pass.slang` writes display color and reverse-Z `SV_Depth`, `selection_outline_pass.slang` draws the block outline, `hand_overlay_pass.slang` lays the hands and their glow over the picture.

A shader with an entry point ends in `_pass`, and Java names it by its path without the extension (`"lighting/sun/sun_shadow_pass"`). Everything else is a module, which others import by its path (`import lighting.emissive.light_grid;`). Always use the whole path, even from the same folder, so that each module has only one name:

| Folder | Modules besides the passes |
| --- | --- |
| `common/` | `frame` (uniforms, camera rays, places in the picture, encodings of the G-buffer), `visible_surface`, `gbuffer_surface` (reads the G-buffer back into a `VisibleSurface`), `surface_point` (one in 16 bytes, for neighbours and the next frame), `scene_effects`, `math`, `color`, `noise` (low-discrepancy and random numbers), `noise_texture` |
| `geometry/` | `ray_traversal` (scene bindings, texture sampling, and `traverse`, the only loop over ray hits), `terrain` (decodes vertices into a `Surface`), `vertex_light_word`, `greedy_mesh`, `texture_filter` (how wide rays are on what they hit) |
| `material/` | `surface_material`, `hit_material`, `brdf`, `relief`, `wet_puddles`, `portals`, `entity_effects`; `ipbr/` with `ipbr` and its parts |
| `translucency/` | `translucent_rays` (rays that go on through water and glass), `translucent_light` (what they make of light from either side), `view_path` (a camera ray's way through them), `water_glass`, `reflection` (what is in front of the end of a reflected ray) |
| `foliage/` | `foliage`, `waving` |
| `lighting/` | `surface_lighting` (vanilla's light levels, direct light, the Nether's haze), `direct_light`, `lit_surface` (what a surface shows once its light is known), `relief_light` (light of a flat face on the slopes of its texture), `reservoir_history` (how much of the past still counts), `neighbor_offsets` (where RTXDI looks for neighbours), and `rtxdi_reservoirs` (where its reservoirs are), which is included and not imported, as RTXDI's headers are |
| `lighting/emissive/` | `light_grid`, `light_candidates`, `light_sample`, `restir_di_bridge` (what RTXDI asks of a renderer) |
| `lighting/indirect/` | `light_path` (the light along a ray, and what it leaves in the radiance cache), `restir_pt_bridge` (what RTXDI asks of a renderer for paths), and `restir_pt_paths`, which is included as well |
| `lighting/radiance_cache/` | `radiance_cache` |
| `lighting/sun/` | `sun_visibility` (how the sun's shadow is stored, with and without SIGMA) |
| `sky/` | `sky`, `atmosphere` (`SkyPalette`), `celestial`, `night_sky`, `clouds`, `cloud_history` (what the clouds pass leaves behind) |
| `air/` | `fog`, `air_layer`, `weather`, `dimension_volumes` |
| `hand/` | `eye_light` (the light at the camera as spherical harmonics), `hand_settings` |
| `post/` | `post_scene`, `post_settings`, `hdr_vignette` (world border warning), `grading` (tonemap and color grading, vignette, dither); `sharp_sample` (reads a picture between its pixels without blurring it); `bloom/` with `bloom_fog`, `distant_light_bokeh` |

Each tracing shader declares a single `RayQuery<RAY_FLAG_NONE>` and passes it to everything that traces. What a ray does with the surfaces on its way is up to an `IHitFilter`, so a new kind of ray needs a new filter instead of a new loop.

Filters test opaque surfaces for holes with `SceneHit.isSolid`, which only reads texture coordinates and the vertex alpha (`CutoutPoint`), and the corners' positions if the ray has a width. It has to agree with `sampleSurface`, so camera rays filter the alpha with their whole footprint here too.

Structs with members that aren't public need an explicit `__init()`: in other modules, Slang leaves those members undefined for `{}` and doesn't warn.

## RenderPearl Vulkan Invariants

1. **Vulkan 1.4 through separate feature structs**: Vanilla is written for Vulkan 1.2 and chains a struct for each newer feature it needs (`synchronization2`, `dynamicRendering`, `vertexAttributeInstanceRateDivisor`). `VkPhysicalDeviceVulkan13Features` and `VkPhysicalDeviceVulkan14Features` contain the same features and may not be chained next to them, so `RayTracingFeatures` uses `VkPhysicalDeviceMaintenance5Features` and `VkPhysicalDeviceHostImageCopyFeatures`. `VulkanPNextStruct` adds each struct only once. Push descriptors have no struct of their own and are enabled by `VK_KHR_push_descriptor`, which vanilla requires.
   - Of these, only `hostImageCopy` is optional in Vulkan 1.4. Ray tracing GPUs have it on current drivers.
   - Compute shaders leave the subgroup size to the driver. RADV already runs those with ray queries as Wave32: asking for it changed nothing on an RX 9060 XT, slowed down the composite pass, and Wave64 was slower for everything that traces.
2. **Layouts**: Vanilla keeps its textures in `VK_IMAGE_LAYOUT_GENERAL`. Sunflower images are transitioned to `GENERAL` on creation and stay there.
3. **Target orientation & depth**: Vanilla's main color target (`R8G8B8A8_UNORM`) is stored bottom-up (row 0 = bottom); main depth (`D32_SFLOAT`) is reverse-Z (`0.0` at far/sky, `1.0` at near).
4. **Frames in flight**: `SunflowerVulkanContext.FRAMES_IN_FLIGHT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT` (`2`). Per-frame uniforms, TLAS slots, dynamic geometry and BLASes, and descriptor set 0 are double-buffered.
5. **Panoramic mode**: `SunflowerRenderer.isActive()` yields to vanilla during panoramic screenshots so six views in one submission do not overwrite the same frame buffers.
