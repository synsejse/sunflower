# Architecture

Sunflower is a Java 25, Vulkan 1.2 + Slang ray-traced renderer built directly on Minecraft 26.3's native Vulkan backend (`com.mojang.renderpearl.backend.vulkan`). It replaces vanilla world rendering with compute ray queries while keeping vanilla's terrain meshing, texture atlases, overlays, first-person hand, and HUD.

## Frame Flow

```mermaid
flowchart TD
    A["Vanilla LevelExtractor + SectionCompileScheduler"] --> B["Mesh workers upload to UberGpuBuffer"]
    B --> C["SectionBlasManager receives meshSet / meshReleased events"]
    C --> D["LevelRenderEvents.BEFORE_RENDER_PASS"]
    D --> E["SectionBlasManager.update (build queued BLASes)"]
    E --> F["TlasBuilder.build (camera-relative TLAS + GeometryRecords)"]
    F --> G["primary_sun.slang compute dispatch (color + depth)"]
    G --> H["vkCmdCopyImage (color) + DepthWriter (reverse-Z depth)"]
    H --> I["Vanilla draws block outline, breaking, gizmos, hand, HUD"]
```

Everything inside `SunflowerRenderer.trace()` runs in a single transient command buffer (`VkContext.runTransient`), submitted right after vanilla clears its main render target and before any render pass opens.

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
│   ├── scene/                            # Zero-copy terrain BLAS, TLAS, and off-screen scheduler
│   └── render/                           # Frame orchestration and uniform packing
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
  - `RenderSectionMixin` / `SectionRenderDispatcherMixin` — notify `SectionBlasManager` when section meshes are uploaded, replaced, or released.
  - `LevelExtractorMixin` — invokes `SectionCompileScheduler` after vanilla schedules visible sections so off-screen sections compile too.
  - `SectionCompilerMixin` / `RenderSectionRegionMixin` — disable vanilla AO and set cardinal lighting to `1.0` while ray tracing is enabled.
- **Render bypass, UI & camera**:
  - `LevelRendererMixin` — skips vanilla sky, terrain, entities, block entities, particles, clouds, and weather draws while `SunflowerRenderer.isActive()`.
  - `GameRendererMixin` — captures the active projection matrix (including view bobbing and FOV) for ray generation and reverse-Z depth reconstruction.
  - `VideoSettingsScreenMixin` — adds a "Sunflower Settings..." button at the top of vanilla's Video Settings screen.
  - `DebugEntrySystemSpecsMixin` — appends VRAM, BLAS compaction, and RT buffer telemetry directly under the GPU driver line in F3 (`DebugEntrySystemSpecs`).

### `config/` — Settings & Persistence

- `SunflowerConfig` — YACL `ConfigClassHandler` writing commented JSON5 to `config/sunflower.json5`.
- `SunflowerConfigScreen` — YACL settings screen grouped into Renderer, Shadows & Lighting (instant live preview), and Scene budgets.
- `SunflowerModMenu` — optional `ModMenuApi` entrypoint (`compileOnly` dependency).

### `vk/` — Vulkan 1.2 Layer

- `VkContext` — wraps vanilla's `VulkanDevice`, queries `VkPhysicalDeviceAccelerationStructurePropertiesKHR` (scratch alignment), loads compiled SPIR-V shader modules (checking `-Dsunflower.shaderDir` before classpath for `F10` reload), executes transient command buffers with memory barriers, and routes deferred destruction through `VulkanCommandEncoder.queueForDestroy`.
- `VkBufferAlloc`, `VkImageAlloc`, `AccelerationStructure`, `ScratchBuffer` — VMA-backed GPU resources (`AutoCloseable`, deferred destruction).
- `ComputePipeline`, `DescriptorSets` — creates compute pipelines and manages `FRAMES_IN_FLIGHT` (`2`) descriptor sets.
- `DepthWriter` — single fullscreen triangle graphics pass (`depth_writer.slang`) that copies traced `R32_SFLOAT` depth into vanilla's reverse-Z `D32_SFLOAT` main depth attachment (which lacks storage-image usage).

### `scene/` — Zero-Copy Geometry & Acceleration Structures

- `SectionGeometry` — extracts per-layer vertex buffer device addresses and offsets directly from vanilla's `CompiledSectionMesh` (`DefaultVertexFormat.BLOCK`, 28 bytes/vertex: `float3 pos`, `RGBA8 tint`, `float2 uv`, `2×int16 light`).
- `QuadIndexBuffer` — shared GPU index buffer (`0, 1, 2, 2, 3, 0` per quad) reused by every terrain BLAS build.
- `SectionBlasManager` & `BlasCompactor` — consumes mesh upload/release events from a lock-free `ConcurrentLinkedQueue`, builds up to two BLASes per section (opaque: `SOLID` + `CUTOUT`; translucent: `TRANSLUCENT`) with `ALLOW_COMPACTION`, queries compacted sizes into per-batch query pools, polls non-blockingly on later frames, and records compacting copies (`VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR`) before replacing the originals via deferred destruction.
- `TlasBuilder` — double-buffered (`FRAMES_IN_FLIGHT = 2`) camera-relative TLAS and `GeometryRecord` storage buffer (`32` bytes/record: `uint64 vertexBuffer`, `uint32 layer`, `float3 origin`, `uint32 firstVertex`). Uses instance mask `1` for opaque and `2` for translucent.
- `SectionCompileScheduler` — walks chunk columns around the camera nearest-first (radius capped at 16, budgeted at 32 sections/frame and 128 total queued) to compile dirty off-screen sections.

### `shaders/` — Slang Pipeline

`build.gradle` compiles every `.slang` file containing a `[shader("compute"|"vertex"|"fragment")]` attribute into `build/generated/shaders/assets/sunflower/shaders/*.spv` (SPIR-V 1.5, column-major matrices, `spvRayQueryKHR`, `-O2`).

- `primary_sun.slang` — main compute pass (`8×8` workgroups); single shared `RayQuery<RAY_FLAG_NONE>` for both primary and sun-shadow traversal.
- `terrain.slang` — decodes `DefaultVertexFormat.BLOCK` vertices through 64-bit buffer device addresses (`uint*`), interpolates attributes, computes geometric triangle normals, and estimates `uvDensity` for mip selection.
- `sky.slang` — procedural sky gradient, sun disc, sun irradiance, and sky ambient.
- `color.slang` — sRGB/linear conversions and filmic tonemapping.
- `depth_writer.slang` — fullscreen triangle vertex + fragment shader writing reverse-Z `SV_Depth`.

## RenderPearl Vulkan Invariants

1. **API 1.2 only**: Vanilla creates its `VkInstance` at Vulkan 1.2, so LWJGL does not load `VK13` entry points. Always use `VK12` plus `KHR*` extension classes.
2. **Layouts**: Vanilla keeps its textures in `VK_IMAGE_LAYOUT_GENERAL`. Sunflower images are transitioned to `GENERAL` on creation and stay there.
3. **Target orientation & depth**: Vanilla's main color target (`R8G8B8A8_UNORM`) is stored bottom-up (row 0 = bottom); main depth (`D32_SFLOAT`) is reverse-Z (`0.0` at far/sky, `1.0` at near).
4. **Frames in flight**: `VkContext.FRAMES_IN_FLIGHT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT` (`2`). Per-frame uniforms, TLAS slots, and descriptor sets are double-buffered.
5. **Panoramic mode**: `SunflowerRenderer.isActive()` yields to vanilla during panoramic screenshots so six views in one submission do not overwrite the same frame buffers.

## Planned Direction

Sunflower is intentionally growing in small, visually verified milestones:

1. **Foundation + raw RT sun shadows + BLAS compaction & F3 telemetry** *(current)*
2. **Dynamic geometry** — entities, block entities, particles, and player shadows/reflections.
3. **Lighting & materials** — realistic atmosphere, water reflections/refraction/absorption, emissive block-light tracing, foliage transmittance, and sprite-based material lookup.
4. **Denoising & multi-bounce GI** — motion vectors + NVIDIA NRD (via Java FFM) feeding soft sun shadows, multi-bounce diffuse GI, and glossy reflections.
