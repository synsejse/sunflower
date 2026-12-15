# Architecture

Sunflower is a Java 25, Vulkan 1.2 + Slang ray-traced renderer built directly on Minecraft 26.3's native Vulkan backend (`com.mojang.renderpearl.backend.vulkan`). It replaces vanilla world rendering with compute ray queries while keeping vanilla's terrain meshing, texture atlases, overlays, first-person hand, and HUD.

## Frame Flow

```mermaid
flowchart TD
    X["LevelExtractorMixin (tag entities, add unseen shadow casters)"] --> Y["DynamicCaptureCollector in submitFeatures"]
    Y --> Z["DynamicMesh (vertices + previous positions)"]
    Y --> I
    Z --> E2
    A["Vanilla LevelExtractor + SectionCompileScheduler"] --> B["Mesh workers upload to UberGpuBuffer"]
    B --> C["SectionBlasManager receives meshSet / meshReleased events"]
    C --> D["LevelRenderEvents.BEFORE_RENDER_PASS"]
    D --> E["SectionBlasManager.update (build queued BLASes)"]
    E --> E2["DynamicScene.build (rebuild dynamic BLASes)"]
    E2 --> F["TlasBuilder.build (camera-relative TLAS + GeometryRecords)"]
    B --> L["LightGrid (emissive blocks of changed sections, grid built in the background)"]
    L --> G
    F --> G["gbuffer.slang (camera rays, motion vectors, glow)"]
    P["FrameUniforms (this and the previous view)"] --> G
    G --> S["sun_shadow.slang (one sharp shadow ray per lit surface)"]
    G --> T["restir_di_temporal.slang (a light from 8 candidates or last frame, 1 ray)"]
    R["Previous frame's reservoirs"] -.-> T
    T -- "reservoirs" --> U["restir_di_spatial.slang (a light from 4 neighbours, 1 ray)"]
    U -- "EMISSIVE_DIFFUSE / SPECULAR" --> V["gi_trace.slang (1 diffuse and 1 reflected ray, each with a shadow ray)"]
    S -- "SUN_SHADOW" --> K["CompositePass: composite.slang (lighting, translucency, tonemap, debug views)"]
    V -- "DIFFUSE / SPECULAR" --> K
    Q["Previous frame's color"] -. "reprojection debug view" .-> K
    K --> H["vkCmdCopyImage (color or debug view) + DepthWriter (reverse-Z depth)"]
    H --> I["Vanilla draws text, outlines, breaking, gizmos, hand, HUD"]
```

Everything inside `SunflowerRenderer.render()` runs in a single transient command buffer (`VkContext.runTransient`), submitted right after vanilla clears its main render target and before any render pass opens. A full memory barrier separates acceleration structure builds, transfers, and graphics from everything else. Between compute passes, `VkContext.computeBarrier` only orders compute shader writes before later compute shader accesses. The sun shadow and first ReSTIR passes have no barrier between them, as neither needs the other.

### G-Buffer

`FrameTargets` owns every screen-sized image and the reservoirs. All images have `STORAGE | SAMPLED` usage, stay in `VK_IMAGE_LAYOUT_GENERAL`, and are recreated together on a resize. Together they take about 89 bytes per pixel, and the reservoirs another 40.

| Image | Format | Contents |
| --- | --- | --- |
| `ALBEDO` | `R8G8B8A8_UNORM` | sRGB texture × tint; alpha is the surface kind (`0` sky, `0.3`–`0.7` lit, `1` unlit), and for lit surfaces how much their block glows |
| `NORMAL_ROUGHNESS` | `R16G16B16A16_SFLOAT` | world-space shading normal, linear roughness (the same for all surfaces, `0` in the sky) |
| `VIEW_Z` | `R32_SFLOAT` | linear view depth, negative in front of the camera, `-1e6` in the sky |
| `MOTION_VECTORS` | `R16G16B16A16_SFLOAT` | previous − current UV, previous − current view depth, `1` on dynamic geometry |
| `SURFACE_META` | `R8G8B8A8_UNORM` | octahedral geometric normal, sky light, block light |
| `TRANSLUCENT_ADD` | `R16G16B16A16_SFLOAT` | light of the nearest translucent surface × alpha, alpha |
| `TRANSLUCENT_MUL` | `R8G8B8A8_UNORM` | what that surface lets through of the light behind it |
| `SUN_SHADOW` | `R8_UNORM` | `1` in the sun, `0` in shadow |
| `EMISSIVE_DIFFUSE`, `EMISSIVE_SPECULAR` | `R16G16B16A16_SFLOAT` | light straight from emissive blocks before the surface's color or reflectance, distance to the block |
| `DIFFUSE`, `SPECULAR` | `R16G16B16A16_SFLOAT` | raw linear RGB radiance for all light except direct sun, plus bounce hit distance |
| `DEPTH` | `R32_SFLOAT` | reverse-Z depth for `DepthWriter` |
| `DEBUG` | `R8G8B8A8_UNORM` | the active debug view, shown instead of the color |
| reservoirs × 2 | buffer, 20 bytes per pixel | each pixel's emissive block, its weight and confidence, and the surface they are for (`reservoir.slang`); last frame's and this one's |
| color × 2 | `R8G8B8A8_UNORM` | the finished frame without debug views; the two take turns, so the previous one can be compared to |

### History

- UV `(0, 0)` is the corner of pixel `(0, 0)`, which is at the bottom left. `prevUV = uv + motion.xy`.
- Previous positions are relative to the *previous* camera. `FrameUniforms` (previous matrices) and `DynamicScene` (previous vertices) each remember that camera. Both take it from `cameraRenderState.pos` exactly once per traced frame, and only `SunflowerRenderer.resetHistory` clears them, together: on disconnect, a level change (portals), and `F7`.
- The eye and the view axis come out of the projection matrix, so view bobbing, hurt tilt, and nausea are part of the motion vectors and of `viewZ`.
- A resize only invalidates the images: `hasHistory` is `0` for one frame, while motion vectors stay valid because they don't depend on the resolution.
- Reservoirs are only reused if the previous frame wrote any (`hasReservoirHistory`), and only where the previous surface is the same one by depth (5 %) and normal (0.9).
- The sky moves as if infinitely far away. What was behind the previous camera points outside of the image.

### Emissive Lights

`LightGrid` looks through a section's blocks whenever vanilla sets its mesh, even to an empty one, at most 1 ms per frame. Sections whose palette has no light-emitting state are done at once. Emitters that fill their whole block, like glowstone and lava, only count if some neighbour lets their light out. When emitters change or the camera has moved 8 blocks, `LightGridBuilder` lays out a new grid on a background thread, which each frame in flight uploads once.

The grid has 32×16×32 cells of 8³ blocks. Emitters are grouped into clusters of 4³ blocks, and each cell lists all clusters that reach into it as an alias table, weighted by power over squared distance. Drawing a light therefore takes constant time and knows its exact probability, no matter whether there is one torch or a lake of lava. A hash table finds the emitter of a block, for glow and for lights picked in earlier frames: these are remembered by a key made from the block's world position, which survives a new grid.

1. **Temporal pass**: draws 8 lights, keeps one in proportion to the light it would give, and drops it if a shadow ray finds it hidden. Then picks between that one and last frame's, whose confidence is capped at 20 frames.
2. **Spatial pass**: picks between the pixel's own light and those of up to 4 neighbours within 24 pixels on the same plane, weighted by the balance heuristic over all their surfaces, and traces a last shadow ray. Its result isn't fed back into the history. Neighbours count for less the longer a pixel's own history is.

Shadow rays end at the cube that encloses what glows in a block, so lamps don't stand in their own light. The points they go to are spread over a sphere in that cube, which makes the shadows soft. The held light isn't in the grid; it is an extra candidate for every pixel (`HELD_KEY`).

### Indirect Light

`gi_trace.slang` traces a diffuse ray (cosine distribution) and a reflected ray (visible GGX normals), and adds ReSTIR's result to both. At each hit it picks the sun or one of 4 drawn emitters by brightness for a single shadow ray. Light is divided by π throughout, so that `color × light` is what leaves a surface.

- Diffuse rays ignore the glow of emissive blocks, because ReSTIR already has their light. Reflected rays see it on smooth surfaces, while ReSTIR provides the highlights on rough ones (`directSpecularShare` fades between roughness 0.2 and 0.4).
- Both images hold linear RGB light without the surface's color or reflectance, keeping albedo demodulated for later denoising. `composite.slang` multiplies them by `color × (1 − F)` and `F` (`specularReflectance`).
- Rays that leave the world count as sky only on surfaces that have some sky light. Underground they have only found a chunk that isn't loaded.

## Package Layout

```text
src/
├── main/java/com/synsenetwork/sunflower/
│   └── Sunflower.java                    # Mod ID & logger
├── client/java/com/synsenetwork/sunflower/client/
│   ├── SunflowerClient.java              # Lifecycle hooks, F7/F10 keys, BEFORE_RENDER_PASS hook
│   ├── config/                           # YetAnotherConfigLib config, settings screen & Mod Menu hook
│   ├── mixin/                            # Vanilla RenderPearl & LevelRenderer hooks
│   ├── vk/                               # Thin Vulkan 1.2 + VMA wrappers on vanilla's device
│   ├── scene/                            # Terrain BLASes, dynamic scene capture, TLAS, light grid, and off-screen scheduler
│   └── render/                           # Frame orchestration, G-buffer, compute passes, and uniforms
├── client/shaders/                       # Slang modules compiled to SPIR-V 1.5
└── gametest/java/.../SunflowerGameTest.java
```

### `mixin/` — Vanilla Integration Points

- **Device & backend setup**:
  - `PreferredGraphicsApiMixin` — returns only `VulkanBackend`.
  - `VulkanFeatureSetsMixin` — appends `RayTracingFeatures.SUNFLOWER_RT` to `requiredFeatureSets()` and `RayTracingFeatures.MEMORY_BUDGET` (`VK_EXT_memory_budget`) to `optionalFeatureSets()`.
  - `VulkanBackendMixin` — adds `VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT` (and `VMA_ALLOCATOR_CREATE_EXT_MEMORY_BUDGET_BIT` when supported) to `vmaCreateAllocator`.
  - `VulkanConstMixin` — adds `STORAGE_BUFFER | SHADER_DEVICE_ADDRESS | ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY` whenever vanilla creates a `VERTEX` buffer.
  - `FrontendGpuDeviceAccessor` — exposes the underlying `VulkanDevice`.
- **Scene capture & meshing**:
  - `RenderSectionMixin` / `SectionRenderDispatcherMixin` — notify `SectionBlasManager` when section meshes are uploaded, replaced, or released, and `LightGrid` when a section may have changed.
  - `LevelExtractorMixin` — invokes `SectionCompileScheduler` after vanilla schedules visible sections so off-screen sections compile too, tags each entity render state with its entity id (`EntityRenderStateMixin` / `DynamicEntityTag`), and extracts shadow-only entities that vanilla culls.
  - `SectionCompilerMixin` / `CardinalLightingMixin` — disable vanilla AO and set cardinal lighting to `1.0` while ray tracing is enabled.
  - `LevelRendererMixin` — swaps the collector of `submitFeatures` for a `DynamicCaptureCollector` and marks where each entity and block entity begins and ends.
  - `RenderTypeAccessor`, `RenderSetupAccessor`, `FlameFeatureRendererInvoker`, `LeashFeatureRendererInvoker` — open up what `DynamicMaterials` and the collector need to know about vanilla's feature rendering.
- **Render bypass, UI & camera**:
  - `LevelRendererMixin` — skips vanilla sky, terrain, clouds, and weather draws while `SunflowerRenderer.isActive()`.
  - `GameRendererMixin` — captures the active projection matrix (including view bobbing and FOV) for ray generation and reverse-Z depth reconstruction.
  - `VideoSettingsScreenMixin` — adds a "Sunflower Settings..." button at the top of vanilla's Video Settings screen.
  - `DebugEntrySystemSpecsMixin` — appends VRAM, BLAS compaction, and RT buffer telemetry directly under the GPU driver line in F3 (`DebugEntrySystemSpecs`).

### `config/` — Settings & Persistence

- `SunflowerConfig` — YACL `ConfigClassHandler` writing commented JSON5 to `config/sunflower.json5`.
- `SunflowerConfigScreen` — YACL settings screen grouped into Renderer, Shadows & Lighting (instant live preview), Scene budgets, and Debug.
- `DebugView` — which internal image to show instead of the finished frame, mirrored by `DEBUG_*` in `frame.slang`.
- `SunflowerModMenu` — optional `ModMenuApi` entrypoint (`compileOnly` dependency).

### `vk/` — Vulkan 1.2 Layer

- `VkContext` — wraps vanilla's `VulkanDevice`, queries `VkPhysicalDeviceAccelerationStructurePropertiesKHR` (scratch alignment), loads compiled SPIR-V shader modules (checking `-Dsunflower.shaderDir` before classpath for `F10` reload), executes transient command buffers, records full and compute-only memory barriers, and routes deferred destruction through `VulkanCommandEncoder.queueForDestroy`.
- `VkBufferAlloc`, `VkImageAlloc`, `AccelerationStructure`, `ScratchBuffer` — VMA-backed GPU resources (`AutoCloseable`, deferred destruction).
- `ComputePipeline`, `DescriptorSets` — creates compute pipelines and manages `FRAMES_IN_FLIGHT` (`2`) descriptor sets, with partially bound arrays. Set 0 is shared between pipelines, set 1 is each one's own.
- `GpuProfiler` — timestamps between passes with `-Psunflower.profile`, otherwise does nothing.
- `TextureTable` — the frame's textures for the bindless `textures[]` array, refilled every frame because vanilla may recreate any of them.
- `DepthWriter` — single fullscreen triangle graphics pass (`depth_writer.slang`) that copies traced `R32_SFLOAT` depth into vanilla's reverse-Z `D32_SFLOAT` main depth attachment (which lacks storage-image usage).

### `scene/` — Geometry & Acceleration Structures

- `SectionGeometry` — extracts per-layer vertex buffer device addresses and offsets directly from vanilla's `CompiledSectionMesh` (`DefaultVertexFormat.BLOCK`, 28 bytes/vertex: `float3 pos`, `RGBA8 tint`, `float2 uv`, `2×int16 light`).
- `QuadIndexBuffer` — shared GPU index buffer (`0, 1, 2, 2, 3, 0` per quad) reused by every terrain BLAS build.
- `SectionBlasManager` & `BlasCompactor` — consumes mesh upload/release events from a lock-free `ConcurrentLinkedQueue`, builds up to two BLASes per section (opaque: `SOLID` + `CUTOUT`; translucent: `TRANSLUCENT`) with `ALLOW_COMPACTION`, queries compacted sizes into per-batch query pools, polls non-blockingly on later frames, and records compacting copies (`VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR`) before replacing the originals via deferred destruction.
- `TlasBuilder` — double-buffered (`FRAMES_IN_FLIGHT = 2`) camera-relative TLAS and `GeometryRecord` storage buffer (`48` bytes/record: `uint64 vertexBuffer`, `uint64 prevPositionBuffer`, `float3 origin`, `uint32 firstVertex`, `uint32 layer`, `uint32 textureIndex`, `uint32 flags`, padding). Uses instance mask `1` for opaque, `2` for translucent, and `4` for shadow-only; primary rays use `1 | 2`, shadow rays `1 | 4`.
- `BlockEmitters` — color, range, position, and size of the light of each block state.
- `LightGrid`, `LightGridBuilder` — see [Emissive Lights](#emissive-lights). The buffer's layout is mirrored in `lights.slang`.
- `DynamicScene` — owns the capture. Groups vertices into objects keyed by entity id or block position and works out their previous positions: copied from last frame where the vertex count is unchanged, otherwise moved rigidly with the object.
- `DynamicCaptureCollector` — a `SubmitNodeCollector` that turns submissions into triangles right away and forwards text, outlines, cracks, and gizmos to vanilla's collector. Overrides Fabric's mesh variants too, which all block models take. Layers that vanilla draws over each other in one plane are lifted 0.5 mm apart.
- `DynamicMaterials` / `DynamicMaterial` — translate a `RenderType` or particle layer into texture slot, layer, and `FLAG_*` bits (dynamic, two-sided, unlit, additive).
- `DynamicVertexConsumer` / `DynamicMesh` — assemble quads, strips, and fans into an unindexed triangle list (`32` bytes/vertex: the 28 terrain bytes plus a `snorm8x4` normal), relative to the camera.
- `DynamicBlasBuilder` — per frame in flight, uploads the mesh sorted into `(mask, texture, layer, flags)` buckets and builds one BLAS per mask with `PREFER_FAST_BUILD`, one geometry per bucket. Unlit geometry lives under the translucent mask so that it casts no shadow. Dynamic instances disable facing culling; the shader culls one-sided candidates by flag.
- `SectionCompileScheduler` — walks chunk columns around the camera nearest-first (radius capped at 16, budgeted at 32 sections/frame and 128 total queued) to compile dirty off-screen sections.

### `render/` — Frame & Passes

- `SunflowerRenderer` — records the frame in order and owns everything that lives as long as the client.
- `FrameTargets` — the screen-sized images described under [G-Buffer](#g-buffer).
- `FrameUniforms` — the `Frame` uniform buffer (400 bytes) and the previous frame's view. Returns a `FrameView` with what the CPU side of later passes needs.
- `CameraView` — one frame's camera: matrices, eye, and forward axis for the shaders.
- `SceneBindings` — descriptor set 0 (uniforms, TLAS, geometry records, textures, light grid), written once per frame for all passes.
- `ScreenPass` — a shader that traces rays for every pixel. `ScreenPass.Shader` lists all five with the images they read and write, in the order of their bindings.
- `CompositePass` — the last compute pass, which also needs the previous frame's color.
- `RenderPasses` — all pipelines of one shader generation; `F10` replaces them together or not at all.
- `RendererStats` — the F3 lines.

### `shaders/` — Slang Pipeline

`build.gradle` compiles every `.slang` file containing a `[shader("compute"|"vertex"|"fragment")]` attribute into `build/generated/shaders/assets/sunflower/shaders/*.spv` (SPIR-V 1.5, column-major matrices, `spvRayQueryKHR` + `sm_5_1` for non-uniform indexing, `-O2`).

Passes (compute, `8×8` workgroups):

- `gbuffer.slang` — traces the camera ray and writes the G-buffer, including motion vectors and the pre-lit translucent layer.
- `restir_di_temporal.slang`, `restir_di_spatial.slang` — pick an emissive block for each surface and light it, see [Emissive Lights](#emissive-lights).
- `gi_trace.slang` — see [Indirect Light](#indirect-light).
- `sun_shadow.slang` — rebuilds each lit surface's position from `viewZ` and traces one sharp shadow ray to the sun.
- `composite.slang` — lights the G-buffer, blends the translucent layer, tonemaps, and draws the debug views. Traces nothing.

Shared modules:

- `frame.slang` — the `Frame` uniforms, camera rays, view depth, octahedral normals, and the constants of the G-buffer and debug views.
- `surface.slang` — reads the G-buffer back into a `VisibleSurface`, for all passes after it.
- `tracing.slang` — scene bindings, texture sampling, and the alpha-tested loops of `trace` (nearest hit) and `isOccluded` (any hit). Each tracing shader passes them a single `RayQuery<RAY_FLAG_NONE>`.
- `lights.slang` — draws, finds, and shades emitters of the light grid, and the glow of their blocks.
- `direct_light.slang` — what a `VisibleSurface` makes of an emitter's light.
- `reservoir.slang` — ReSTIR's reservoirs and weighted random selection.
- `brdf.slang` — GGX: response to one light, reflectance for light from all around, and microfacet sampling.
- `lighting.slang` — sun, sky, and block light on a surface from vanilla's light levels.
- `noise.slang` — spatiotemporal low-discrepancy noise (R2 sequence along a Hilbert curve), independent random numbers, and sampling of discs, spheres, and hemispheres.
- `terrain.slang` — decodes `DefaultVertexFormat.BLOCK` and `DynamicMesh` vertices and previous positions through 64-bit buffer device addresses (`uint*`), interpolates attributes, computes geometric and shading normals (turned towards the viewer on two-sided surfaces), and estimates `uvDensity` for mip selection.
- `sky.slang` — procedural sky gradient, sun disc, sun irradiance, and sky ambient.
- `color.slang` — sRGB/linear conversions and filmic tonemapping.
- `depth_writer.slang` — fullscreen triangle vertex + fragment shader writing reverse-Z `SV_Depth`.

Structs with members that aren't public need an explicit `__init()`: in other modules, Slang leaves those members undefined for `{}` and doesn't warn.

## RenderPearl Vulkan Invariants

1. **API 1.2 only**: Vanilla creates its `VkInstance` at Vulkan 1.2, so LWJGL does not load `VK13` entry points. Always use `VK12` plus `KHR*` extension classes.
2. **Layouts**: Vanilla keeps its textures in `VK_IMAGE_LAYOUT_GENERAL`. Sunflower images are transitioned to `GENERAL` on creation and stay there.
3. **Target orientation & depth**: Vanilla's main color target (`R8G8B8A8_UNORM`) is stored bottom-up (row 0 = bottom); main depth (`D32_SFLOAT`) is reverse-Z (`0.0` at far/sky, `1.0` at near).
4. **Frames in flight**: `VkContext.FRAMES_IN_FLIGHT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT` (`2`). Per-frame uniforms, TLAS slots, dynamic geometry and BLASes, and descriptor sets are double-buffered.
5. **Panoramic mode**: `SunflowerRenderer.isActive()` yields to vanilla during panoramic screenshots so six views in one submission do not overwrite the same frame buffers.

## Planned Direction

Sunflower is intentionally growing in small, visually verified milestones:

1. **Foundation + raw RT sun shadows + BLAS compaction & F3 telemetry** *(done)*
2. **Dynamic geometry** — entities, block entities, particles, and player shadows, with previous positions *(done)*.
3. **G-buffer & motion vectors** — multi-pass G-buffer, camera/entity motion vectors, and debug views *(done)*.
4. **Emissive lights, indirect light & reflections** — light grid, ReSTIR DI, and one bounce of diffuse and reflected light *(current)*.
5. **Visuals & materials** — realistic atmosphere, water reflections/refraction/absorption, foliage transmittance, and sprite-based / LabPBR material lookup.
6. **Denoising, upscaling, frame generation & optimization** — NVIDIA NRD (soft shadows + diffuse/specular denoising), upscaling/framegen, and performance tuning once the core visuals are dialed in.
