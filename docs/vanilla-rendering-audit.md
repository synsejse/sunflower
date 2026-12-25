# Minecraft rendering audit at `f23d229`

Minecraft 26.3, Sunflower `f23d229`, Linux, 20 December 2026. This is an investigation of that revision.
The trials ran in a disposable checkout. The findings below describe the renderer at that revision.
For the resulting implementation, see [the frame flow](architecture.md) and
[the measurements and remaining costs](limitations.md#memory--performance).

## Where the work went

- `d072c97`, `b4258fb` and `004f52d` remove unused weather, sorting, wireframe and terrain binding work.
  Fabric keeps the events on either side of the empty terrain groups.
- `965cedc` and `3f2615c` transfer section materials once and share one cache within each extraction.
  Workers still own snapshots while Minecraft edits the world.
- `8103cc5` and `999f9f2` reduce heap increments and batch uploads from mapped pages.
  Minecraft and the acceleration structures use the same device-local terrain vertices.
- `c7ca8b3`, `d70d264` and `976e97e` share the entity walk, hand submission and current mesh positions.
  The previous frame survives where motion needs it.
- `290d993` and `ddd71f8` blend ordinary hands and draw color and depth directly into the main target.
  Glow, frame generation, HDR and custom outlines still need a separate picture in some modes.
- `f21d827` tracks texture binding changes by object identity. Each idle set catches up independently.

### Second pass on `f7dc2f1`

- `05745bf` shares each model or fluid call's quad ranges across materials, overlays and foliage.
  The emitting call distinguishes water from a waterlogged model without guessing from tint or position.
- `8c684fe` keeps uniform material ranges compact on the worker. Mixed IDs copy into the staging slice.
- `5cc74a3` stores greedy meshing scratch arrays with Minecraft's section buffer packs. Each section
  starts with its own row map so the preceding build cannot affect the order of the packed faces.
- `bb60eb8` projects hand bounds while the four corners are still together. `ad41278` uses Minecraft's
  cached HUD projection and skips placement when the hands are hidden.
- `f2169ac` takes motion from the previous particle or the camera once. `08d3c00` skips the transform
  request when the vanilla particle renderer has no groups to draw.

The second pass ran in the main project using temporary game-test worlds. The comparison counters and
reference implementations are removed. `docs/limitations.md` as of commit `6159c8f` has the allocation counts,
the forest benchmark and the limits of each check, and [Memory & Performance](limitations.md#memory--performance)
what it all takes.

## Findings at the audited revision

**The two renderers already share the bulk of the terrain.** Sunflower reads the same 28-byte vertices
that Minecraft uploads. It also samples vanilla's texture views. The biggest opportunities I found are
in the trip to those buffers, the space left unused in them, and how long the CPU keeps the inputs.
There are also a few places where Minecraft prepares a draw that Sunflower has already suppressed.

### Priorities at the audited revision

| Order | Change | Evidence | Main check before shipping |
| --- | --- | --- | --- |
| 1 | Skip vanilla precipitation mesh preparation and the outer translucent resort loop during tracing | Both paths bypassed in the trial. Rain lost 48.2 KiB of uploads per frame and kept 441 columns | Snow, weather off, world border, panorama |
| 2 | Hand section materials to the pending build once | 18.0 MiB of arrays reachable through installed meshes in the forest, zero through that reference in the trial | Delayed builds, replacements and reloads |
| 3 | Share the region cache for one extraction | 2,494 overlapping section keys during load | Rapid edits at the edge of the frustum |
| 4 | Skip extraction of vanilla ground shadows for captured world entities | 220 unused pieces per rainy frame in the cow scene | Preserve hidden casters, UI previews and vanilla frames |
| 5 | Reduce terrain heap growth increments, starting with the index heaps | 156 MiB less buffer capacity in the combined trial | Large single allocations, fragmentation and time until terrain appears |
| 6 | Use mapped chunk staging when safe | The existing mapped path handled a full load under validation and removes one CPU copy | Ring capacity, worker stalls, memory footprint and frame times |

The first four have narrow ownership boundaries. The last two change how the terrain allocator behaves.
The trials below establish how much work can be removed. `docs/limitations.md` as of commit `6159c8f` has a short
timing comparison of the resulting implementation as a whole.

## From extraction to presentation

The Minecraft locations below are in the generated client sources, mostly under
`net/minecraft/client/renderer`. Sunflower names refer to `src/client/java/com/synsenetwork/sunflower/client`.

| Stage | What Minecraft still does | What Sunflower uses or replaces |
| --- | --- | --- |
| Extract | `GameRenderer.extract` and `extract/LevelExtractor.extract` collect camera, fog, sky, weather, section updates, entities, particles and outlines | `LevelExtractorMixin` adds offscreen sections and hidden casters. `LevelRendererMixin` suppresses terrain draw groups |
| Build | `chunk/SectionCompiler` and Fabric's model renderer emit blocks and fluids on workers | `SectionCompilerMixin` records materials. The mesher tags and reorders the same vertex data before upload |
| Prepare | `LevelRenderer.render` submits features, prepares transparency and schedules the frame graph | `DynamicCaptureCollector` takes world geometry. Selected overlays continue to vanilla. Classic transparency is forced while tracing, cloud draws and the sky pass are suppressed |
| Trace | Fabric invokes `LevelRenderEvents.BEFORE_RENDER_PASS` before opening the main pass | `SunflowerClient` enters `SunflowerRenderer` outside the render pass. It updates structures, traces, lights and filters the picture, then supplies color and reverse-Z depth |
| Finish world | Minecraft executes feature groups, overlays, world border and callbacks, then processes section builds and uploads | Sunflower still needs those uploads for upcoming frames and the resulting visibility and section state |
| Hands and HUD | `GameRenderer.render3dHud` changes projection, clears depth, submits hands, screen effects and crosshair, then the GUI follows | `GameRendererMixin` finishes the traced world and routes hand submissions. Frame generation may keep the world separately from the HUD |
| Present | Vanilla owns the main target, surface, screenshots and normal blit | `HdrOutput` and the Vulkan surface hooks handle HDR composition and generated frames when enabled |

Use `SunflowerRenderer.isActive()` for render-thread decisions about the current frame. During panorama capture
`isEnabled()` can still be true while `isActive()` is false. Worker jobs need a stable meshing decision.
Avoid asking a worker to read live camera state. Keep the renderer-absent, disabled, menu and reload paths intact.

## Terrain and ownership

### Share the snapshot, keep the worker isolation

`LevelExtractor.extract` around line 165 creates a `RenderRegionCache` for dirty visible sections.
Just before `extractVisibleEntities`, `LevelExtractorMixin` runs `SectionCompileScheduler.schedule`,
which creates a second cache. Vanilla already clears the dirty flag for its scheduled sections.
The duplication is in the **neighbors**. Each region needs a 3 × 3 × 3 neighborhood.
`chunk/SectionCopy` copies the block entity map and, for nonempty sections, block state data.

The trial passed the cache from that same invocation to the scheduler. For each extraction with both kinds
of work, it counted the unique neighborhood coordinates on each side and their intersection. Across 238 such
extractions during load, 2,494 of 74,405 combined keys overlapped (3.4%). Empty neighbors are cheaper.
This count cannot be read as a percentage of heap bytes or time. End the cache at the extraction boundary.
Workers must keep their snapshots even if the player edits a chunk while a job is queued.

There is a second level of sharing to investigate in block entity heavy areas. Each `SectionCopy` calls
`ImmutableMap.copyOf(levelChunk.getBlockEntities())` for the whole column, including when its section
contains only air. Count nonempty maps copied at multiple heights in one extraction. If significant,
one immutable map per column in that same cache could serve all heights. Preserve the same snapshot time.

A second opportunity is the scheduler's idle scan. It can visit 128 columns each frame. Its 32-section
budget is checked between columns, so one column can take it past the budget. Count empty visits before
adding a dirty queue. Any queue must handle newly loaded columns, changes of radius and view area reuse.

### Static quads already have one vertex buffer

1. `SectionCompiler.compile` tessellates block models and fluids. Sunflower suppresses baked ambient shading
   and directional darkening where it hooks them. Preserve face culling, tint, atlas coordinates, lighting
   data and the Fabric model path. The upper bits of the light word carry additional Sunflower data.
2. `SectionMaterialRecorder.finish` processes overlays, partitions waving foliage, builds joined-face maps
   and marks translucent blocks in the original layers. Joined rectangles still need the source faces
   for per-cell texture and material lookup. Foliage needs rest positions as well as deformed geometry.
3. `SectionRenderDispatcher` uploads the layers. `VulkanConstMixin` enables device addresses and acceleration
   structure build input usage. `SectionGeometry.of` gets the buffer address and the slice offset under
   the upload lock. It derives quad counts from the draw's index count, never from padded allocation sizes.
4. The acceleration structures, shared quad indices, indices for joined faces and material lookup tables
   serve different consumers. Dropping vanilla's vertex allocations invalidates both build inputs and
   shader reads. Voxy builds a separate distant representation from its own world data.

### Remove one CPU copy on the upload path

The generated sources show the following path for a chunk on RenderPearl Vulkan.

| Step | Location | Data movement |
| --- | --- | --- |
| Worker finishes the layer | `com/mojang/blaze3d/vertex/StagingBuffer.tryAppend` | Copies the mesh into a shared CPU allocation. This lets the worker release its builder |
| Render thread drains staged allocations | `UberGpuBuffer.uploadStagedAllocations`, `StagingBuffer.Cpu.copyTo` | Passes a slice to `writeToBuffer` |
| Vulkan records the upload | `com/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder.writeToBuffer` and `VulkanTransientMemory.upload` | Copies those bytes again into mapped Vulkan staging memory and records a GPU copy into the terrain heap |
| Sunflower builds and traces | `SectionGeometry`, `SectionBlasManager` and `TlasBuilder` | Reuses the destination buffer by address |

`VulkanDevice` advertises persistent mapping but sets `writeToBufferIsSlow` to false.
`StagingBuffer.create` requires both flags for its mapped path. In the copy-count run, 25,387 chunk
uploads passed **742.9 MiB** through the extra CPU copy during load. Another 102.9 MiB went through it
during the next 60 stationary ticks. This is cumulative traffic, including replacements and index data.
The camera being still did not mean the world was idle.

A separate trial selected vanilla's `PersistentlyMapped` path only for the chunk staging buffer.
It handled 24,875 uploads totaling 727.7 MiB during load. The worker copied directly into mapped staging
and `copyToBuffer` recorded the transfer into device-local terrain. The two runs processed slightly different
workloads. The difference between their totals is unrelated to the saving of one CPU copy per uploaded byte.

The tradeoff is significant. The CPU path requests 98 MiB. The mapped path requests three 49 MiB buffers
through `MappableRingBuffer`, with 49 MiB available in the current slot. Backend transient memory is separate.
The largest observed upload during load was about 654 KiB. Large modded layers can exceed the slot.
A full buffer can leave a worker retrying, and slot reuse can wait on a fence. The Vulkan encoder rejects
waiting for the current submission. Test sustained flight, rebuild bursts, oversized layers, early submission
and machines with different host-visible memory before selecting this path. Scope it to the chunk allocator.
Do not change device hints globally or move long-lived tracing geometry to host memory.

**Both paths still issue a broad barrier for every copy.** See `VulkanCommandEncoder` lines 201–209 and
442–465. Both `writeToBuffer` and `copyToBuffer` record one copy followed by an all-commands memory
barrier. That means 25,387 such barriers for terrain during the copy-count load alone. Profile this
separately. A possible batch groups independent regions by source and destination buffer, then orders
the batch before its first consumer. Prove that callbacks, freed slices, earlier draws and acceleration
structure reads cannot overlap any writes. Keep RenderPearl's general synchronization intact elsewhere.

### Reserve less terrain memory

`SectionRenderDispatcher` lines 68–75 gives each layer its own vertex and index allocator.
`UberGpuBuffer` grows each in fixed increments. Unused capacity in one layer cannot satisfy another.

| Forest after 305 + 60 ticks | Baseline | Smaller heaps |
| --- | ---: | ---: |
| Installed nonempty layers | 8,737 | 8,733 |
| Translucent layers with sorted indices | 999 | 997 |
| Vertex payload | 293.0 MiB | 292.0 MiB |
| Vertex allocations | 4 × 128 MiB | 12 × 32 MiB |
| Sorted index payload | 0.93 MiB | 0.92 MiB |
| Index allocations | 1 × 32 MiB | 1 × 4 MiB |
| Total observed buffer capacity | 544 MiB | 388 MiB |

The counter walked the whole view area under the dispatcher lock, including hidden sections, and summed
`GpuBuffer.size()` once per distinct buffer backing a live slice. Vertex payload is four 28-byte vertices
per six draw indices. Index payload uses each draw's index type. The **156 MiB** difference excludes
buffers without live slices, staging, acceleration structures, driver allocation overhead and residency.

Start with the index heap. The vertex change tripled the number of heaps searched in this sample.
`uploadTerrainBuffersToGpu` breaks out of its layer loop after a vertex heap change. More growth events
can delay a later layer. Vanilla also asserts that each new allocation fits the heap. A production design
needs an aligned oversized allocation path and tests at the largest supported distances with complex models.

### Release the material arrays with their last CPU consumer

`SectionCompiler.Results` passes the same `SectionMaterials` reference to `CompiledSectionMesh`.
When all layers have uploaded, `RenderSectionMixin` calls `SectionBlasManager.meshSet`.
`SectionGeometry.of` captures the reference for the queued build. The installed mesh retains it as well.
After the queue drains, that mesh can keep the arrays alive until the section is replaced.

The baseline forest had 9,475,584 bytes of material ID array capacity for 5,485,494 bytes of IDs,
plus 9,411,856 bytes of joined-face maps. Clearing the holder after the handoff reduced those arrays
reachable **through installed meshes** to zero. This removes a long-lived reference to 18.0 MiB of arrays
in that sample. Pending builds still own their inputs. There was no whole-heap or garbage collection measurement.

Use a single ownership transfer under the upload lock. Keep the reference in `SectionGeometry` until
`SectionBlasManager.prepareSections` has prepared all the still, waving and translucent parts, or the job
is discarded. Check `RenderSection.checkSectionMesh` for repeated installation, queued replacement and a
mesh built while tracing was disabled. Never clear the arrays themselves while work can be pending.

### Keep the initial translucent sort for now

`LevelRendererMixin` suppresses `scheduleResort` per section. The caller
`LevelRenderer.scheduleTranslucentSectionResort` still walks nearby sections and a rotating subset of the
visible list. The trial skipped that outer method while tracing. This avoids traversing candidates.

The initial sort in `SectionCompiler.compile` is separate. `MeshData.sortQuads` builds centroids and indices
for vanilla transparency. The baseline held about 0.93 MiB of centroid payload alongside the sorted indices.
Sunflower traces its own triangle order, but `Minecraft` can render six panorama views with the same meshes.
F7 requests a rebuild when switching modes. Panorama capture can yield to vanilla without that rebuild.
Keep initial sorting until there is a tested way to restore valid sorted geometry before the first vanilla
view. Substituting sequential quad indices changes transparency order.

## Per-frame work

### Weather and sky

`LevelExtractor` populates `WeatherRenderState`. Sunflower's `WeatherColumns.write` consumes the rain and
snow columns, including offsets and light. `LevelRenderer.prepareTranslucents` also calls
`WeatherEffectRenderer.prepare`, which expands those columns into a vanilla mesh and uploads it.
The existing mixin skips the later draw in `executeClassicTransparency`. The trial skipped only the
prepare call as well.

| Rain scene | Baseline | Trial |
| --- | ---: | ---: |
| Sampled frames | 240 | 241 |
| Extracted columns per frame | 441 | 441 |
| Vanilla weather uploads | 240 | 0 |
| Vanilla weather vertex bytes per frame | 49,392 | 0 |

Keep precipitation simulation, sound, world border preparation and shared index buffer sizing.
Only skip column extraction with the effect disabled after checking every consumer and state reset.
Cloud rendering is already disabled when tracing. `addSkyPass` is intercepted after sky renderer setup.
Sky mesh construction is mostly a startup cost. `Atmosphere` still reads extracted sky state for the sun,
moon and dimension. Removing that state would change the lighting.

### Entities, particles and hands

- **Ground shadows.** `entity/EntityRenderer.extractShadow` probes the ground and builds projected shadow
  pieces. `EntityRenderDispatcher.submit` delivers them to `DynamicCaptureCollector.submitShadow`, which
  discards them. The baseline passed 52,800 pieces in 240 rainy frames. The trial cleared the pieces and
  radius and skipped extraction, keeping 24 visible and one hidden entity per frame in both samples.
  Scope a production hook to the captured world extraction, including hidden entities. The exploratory hook
  applied broadly while tracing. Preserve UI previews, vanilla views and geometry used to cast traced shadows.
- **Entity scans.** `LevelExtractor.extractVisibleEntities` visits the world. The mixin collects visible IDs
  in a set and walks entities again for hidden casters within 48 blocks. `EntityLights.update` can walk them
  again. First try reusing the ID set. Then consider collecting candidates during extraction before culling.
  Light eligibility, caster eligibility, explosion timing and previous-frame identity have different rules.
- **Dynamic vertices.** `DynamicVertexConsumer` expands a quad to six vertices. `DynamicMesh` also records
  current and previous positions. `DynamicBlasBuilder.upload` gathers runs into mapped buffers.
  All 2,880,402 dynamic vertices counted in the rainy trial came from quads. Four vertices with shared
  indices could remove one third of vertex records in that scene. An earlier combined shader experiment
  regressed the G-buffer pass from 2.23 to 3.03 ms. Test indexing alone.
  A smaller change would gather previous positions straight into the mapped destination once run offsets
  are known. Preserve particle identities, mixed primitives, hand transforms and motion history.
- **Hands.** `SunflowerRenderer.captureHands` submits traced geometry. `GameRenderer.renderItemInHand`
  then submits through an overlay collector and opens a render pass unconditionally. In the copy-count
  run the prepared hand frame was empty on all 240 rainy frames with an oak sapling. Guard the empty
  pass as vanilla already does for screen effects. Preserve the collector for maps and other overlays,
  matrix stack cleanup, prepared frame closure, the HUD depth clear and crosshair. Avoiding the second
  submission as well requires collecting overlays once with the right projection and draw order.

### The main pass is also a callback boundary

The feature frame at `LevelRenderer.executeSolid` was empty in all 168 stationary and 240 rainy baseline
frames. Some loading frames contained features. The check covers the feature dispatcher only.
It says nothing about independent world border draws, Fabric listeners or other render passes.

`extractSectionDrawGroups` is already cancelled. `prepareChunkRenders` and the indirect path can still
construct empty lists, maps and uniforms. `ChunkSectionsToRender.renderLayers` binds terrain resources
before checking groups. Prefer an empty-data fast path inside that work. Preserve the surrounding
`renderGroup` calls and inspect Fabric rendering v1's `LevelRendererMixin` before moving any boundary.
Fabric's before-pass event runs Sunflower itself. Other hooks surround the opaque and translucent phases.
Outlines, names, block destruction, gizmos and custom geometry can still arrive through vanilla.

Keep section compilation, uploads, the visibility graph and visible block entity handling. The lightmap
updates conditionally and vanilla overlays can sample it. `GameRenderer.render` and the level frame graph
both clear the target. Check intervening listeners, attachment load operations and partial output before
removing a clear. The later depth clear in `render3dHud` serves a different projection.

### Other repeated work worth measuring

- `TextureTable` registers existing image views and samplers. `SceneBindings` writes the array every frame.
  In the copy-count run the ordered view and sampler handles matched the previous use of that frame slot
  on 169 of 169 stationary frames and 240 of 240 rainy frames. Cache per descriptor set and invalidate
  on resource replacement, descriptor reallocation and reload. Raw handle reuse can look like a cache hit.
  Only 11 and 9 entries per frame were observed respectively, so measure before adding lifecycle complexity.
- `LightGrid.findEmitters` checks the palette before inspecting all 4,096 positions. In the stationary
  baseline 683 of 1,687 dequeued updates reached the scan. Count repeated coordinates and reasons for
  dirtiness. Candidate positions could be recorded during compilation if light-only updates and changes
  while a job is pending still produce current results.
- The wireframe branch in `SunflowerRenderer` comes after light, atmosphere, effect and weather work.
  Gate uploads that its shader never reads. Test switching back with valid temporal history.
- `LevelRenderer` allocates an entity outline target and `GameRenderer` a separate 3D HUD depth target.
  Their consumers are conditional. Lazy allocation needs resize, resource pool, outline and post-effect
  coverage. Leave these alone until profiling separates them from the much larger terrain allocations.

## Color, depth and presentation

`SunflowerRenderer.show` obtains the backdrop from `HdrOutput`, copies color into the main target and
uses `DepthCopyPass` to write the traced reverse-Z depth. The depth shader handles crop and scaling.
A storage color image with float depth cannot simply replace the depth attachment. Vanilla's
`com/mojang/blaze3d/pipeline/MainTarget` also lacks storage image usage in this configuration.

Two ways to avoid intermediate image copies deserve separate trials.

1. For a normal SDR frame with no selection overlay needing the original backdrop, combine final display
   mapping and the depth draw into a fullscreen graphics pass targeting vanilla color and depth. This
   could eliminate the intermediate color copy. Check target format, dithering, vignette, frame warp,
   upscaling and debug views. The selection shader reads the undisturbed backdrop. HDR composition also
   needs the picture before vanilla overlays to recover their contribution.
2. For hands without glow, `hand_overlay_pass.slang` computes premultiplied color over the background.
   A scissored draw with source factor `ONE`, destination factor `ONE_MINUS_SRC_ALPHA` and RGB writes
   only could avoid `HandLayerPass.draw` copying the covered rectangle. Verify color space and rounding.
   Glow reads the background for linear-light composition and may cover the whole screen. Frame generation
   already reuses the saved SDR world view when available.

The main target still carries vanilla overlays, screenshots and the GUI. `FrameGenerator.keepWorldPicture`
separates the world from later HUD draws. HDR and presentation hooks use that distinction. Direct swapchain
output would need to preserve all of those consumers.

## How the evidence was collected

- Generated Minecraft common and client sources with `nix-shell --run './gradlew genSources'`.
  Examined the generated 26.3 code, Fabric rendering v1 `27.3.4+12f409e25d`, Indigo `9.1.30+b9d63e335d`,
  the registered Sunflower mixins, renderer and shaders. Local extracted trees are in
  `build/render-audit/vanilla` and `build/render-audit/fabric`. A clean build can remove them.
- Used a disposable copy with temporary counters and an abbreviated landscape game test. Four sequential
  muted headless runs used `runClientGameTest -Psunflower.validation -Psunflower.scenes=landscape` under
  `nix-shell`. The stock landscape test does not contain these counters. No player saves were used.
- Linux, Radeon RX 9060 XT on RADV, Ryzen 5 9600X, 1280 × 720 window, 12 chunks, normal generated world,
  seed `-310887133661375858`, time fixed at 1950. Spectator camera `14.823 87 58.499 -72.3 23` for 305 ticks,
  then a 60-tick stationary sample. Creative camera `14.5 120 51 0 15` at a stone platform with 24 cows
  with AI disabled, rain and an oak sapling in hand. Allowed 150 ticks, then sampled 80 ticks.
- Local logs under `build/render-audit` contain the `AUDIT` lines. `baseline.log` and `trial.log` cover
  ownership, heap sizes, region cache sharing, weather, shadow extraction and resort scheduling.
  `copies.log` and `mapped.log` isolate the staging choice with extra hand and texture counters.
  All four exited successfully with zero VUIDs, synchronization hazards or device losses. Each had
  the known vanilla anisotropic filtering option error. Temporary counters and trial hooks were removed.
- These are workload counts and allocation snapshots. Section scheduling varies between runs. There was
  no controlled performance or visual comparison. Snow, panorama, F7, resource reloads, glowing hands,
  HDR, frame generation, other mod combinations, multiplayer, large render distances, Windows and other
  GPUs remain unverified in these trials.
