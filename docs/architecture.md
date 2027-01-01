# Architecture

Sunflower replaces vanilla's drawing of the world with compute shaders that trace rays, on Minecraft 26.3's own Vulkan device (`com.mojang.renderpearl.backend.vulkan`). Vanilla still meshes the terrain, animates the entities and draws its overlays and the HUD.

What a class or a pass does stands in the class or the shader. This document has what they can't tell on their own: how a frame goes through all of them, what two places have to agree on, and why things are as they are, with what was tried and dropped.

## A Frame

`SunflowerRenderer.render` runs after vanilla has cleared its main target and before any render pass opens. It goes through five parts, each with a class that has the order of its steps:

| Part | Class | What it does |
| --- | --- | --- |
| Scene | `scene/Scene` | Takes what vanilla has meshed and submitted, builds the acceleration structures |
| Environment | `render/EnvironmentPasses` | Draws what the other passes look up: colors of the sky, beams of the End, caustics, wakes |
| Light | `render/LightPasses` | Traces the camera rays and all light, denoises it and adds it up to linear light |
| Picture | `render/PicturePasses` | Upscaling or TAA, rain, long exposures, eye adaptation and bloom: an exposed picture |
| Output | `render/FrameOutput` | Frame warp, hands, display mapping, HDR and generated frames |

```mermaid
flowchart LR
    M["Mesh workers"] --> S["Scene: BLASes, light grid, TLAS"]
    E["Submitted entities"] --> S
    V["Voxy's storage"] --> S
    S --> G["Camera rays"]
    G --> R["Sun, emitters, indirect light, reflections"]
    G --> A["Light in the air, clouds"]
    G --> L["Light on water and glass"]
    R --> D["Denoisers"]
    L --> D
    D --> T["Water and glass"]
    T --> C["Composite"]
    D --> C
    A --> C
    C --> P["Upscaler or TAA, rain, exposure"]
    P --> W["Frame warp, hands, display mapping"]
    W --> O["Vanilla's overlays, HUD, generated frames"]
```

- All of it is recorded into one command buffer, or into two with the [frame warp](#frame-warp), which looks at the mouse again in between. At vanilla's `render3dHud`, `FrameOutput.endWorld` records one more, as by then the main target has all of the world and nothing of what stays in place on screen.
- New images need commands of their own, so everything that may make some (`prepareImages`, `beginFrame`) comes before the recording.
- A view of a buffer shows exact values and skips everything after the light. A view of noisy light skips the denoisers, which start over in the next frame.
- `isActive` is off while vanilla takes a panorama: its six views share one submission and would overwrite each other's uniforms.

## Packages

```text
client/
├── data/        what shaders read, and every type that two sides have to agree on
├── gpu/         our own layer over Vulkan: memory/, pipeline/, acceleration/, GpuCommands, Barriers
├── scene/       what rays meet: section/, distant/, dynamic/, foliage/, light/, material/
├── render/      the parts of a frame: frame/, environment/, lighting/, upscale/, post/, photo/, hand/, warp/, hdr/, framegen/
├── nrd/ fsr/ dlss/   vendors' libraries through java.lang.foreign
├── natives/     where those libraries are found
├── config/      settings, their screen, and what F9 and the device report show
├── loading/     holds Minecraft's loading screen until the shaders are compiled
└── mixin/       hooks into vanilla, in folders like its packages
```

- **`gpu` is the only package that knows Vulkan**, apart from the vendors' libraries, which want its handles, and the classes that show a picture on screen (`HdrDisplay`, `FramePresenter`, `FramePacer` and the mixins of vanilla's backend). Everything else records through `GpuCommands` and names buffers, images and bindings by our own types.
- **`data` has one side of every layout that a shader has the other side of.** `scene` and `render` fill these types in. They know nothing of either.
- **`scene` knows nothing of `render`.** It could feed another renderer.

### What Java and Slang Share

- A struct that a shader reads is a type of the same name in `data`. It is a `ShaderStruct`: it writes itself through `Std140Writer`, and its `SIZE_BYTES` is checked against what it has written. `Frame` is the one that all shaders read, and the only one that is filled in piece by piece.
- Words with packed bits have one owner on either side: `GeometryFlags`, `LightWord`, `GreedyMesh`, `LightGridWords` and others in `data`, and the module that its comment names.
- `SurfaceMaterial` exists twice as well. Its groups are ranges, so the order matters. The Gradle task `checkMaterials` fails the build if the two differ.
- `Frame.features` has hardly a bit left. What still holds of the last frame is in `Frame.kept`.
- Structs that only live on the GPU (reservoirs, `SkyPalette`, `EyeLight`) have only their size in Java, beside the buffer.

## Vulkan

- **Version**: Vulkan 1.4 is required. Vanilla is written for 1.2 and chains a struct for each newer feature that it needs. `VkPhysicalDeviceVulkan13Features` and `…14Features` have the same features in them and may not be chained beside those, so `RayTracingFeatures` uses the structs of single extensions. Vendors' needs are optional feature sets.
- **Layouts**: Every image stays in `GENERAL`, as vanilla's do.
- **Orientation**: Row 0 of vanilla's main target and of all our images is the bottom of the screen. NGX and FSR are told the axes accordingly. Depth is reverse-Z, 0 in the sky.
- **Frames in flight**: Two. Whatever the CPU writes each frame exists twice (`FrameBuffers`, the slots of `TlasBuilder`, `DynamicBlasBuilder` and `SceneBindings`). What only the GPU writes exists once, as frames run one after the other.
- **Barriers** are named after the work that they separate and wait for just that. The end of each command buffer has a full one, as vanilla may do anything next and the next frame reuses scratch memory. No vendor says which stages its first and last commands run in, hence `aroundVendorCommands`.
- **Descriptors**: Set 0 (`SceneBindings`) is shared by all passes and comes from a pool, as its texture array is too large to push. All others are pushed.
- **Addresses** on RADV can have bit 63 set. They are unsigned.
- **Subgroup size** is the driver's choice. RADV runs shaders with ray queries as Wave32 already. Asking for it changed nothing on an RX 9060 XT and slowed down the composite pass, and Wave64 was slower for everything that traces.
- **Pipelines** compile on workers from the start of the client on, and Minecraft's loading screen waits for them. F10 swaps all that have changed between two frames, or none if one fails to compile.

### Shaders

`build.gradle` compiles each file with an entry point (`*_pass`) to SPIR-V. Everything else is a module, imported by its whole path, also from the same folder, so that it has only one name.

- **`-O0`**: slangc inlines every function at all other levels. NVIDIA's driver then runs out of registers in `restir_pt_initial_pass.hlsl`, which takes four times as long. On RADV, `gi_diffuse_pass.slang` needs 96 registers, 112 with `-O1` and 128 with `-O2`. [Development](development.md#slow-shaders) has how to measure that.
- **Registers decide how fast a pass that traces is**, by how many of its waves fit a SIMD. That is why some passes come in two: the G-buffer with and without the rays that look for a roof above puddles (120 and 96 registers on an RX 9060 XT, and 8 % faster without), sun shadows in water and out of it (120 and 96), and diffuse light and reflections.
- **One `RayQuery` per shader**, passed to everything that traces. `traverse` in `ray_traversal.slang` is the only loop over hits. A new kind of ray is a new `IHitFilter`.
- **`.hlsl` files** are those that need NVIDIA's headers for paths, which use templates that slangc only takes in such files. They import our modules all the same. The headers stay as they are, as their licence asks for.
- **Structs of another module** need `public __init()` if any of their members isn't public. `{}` leaves those undefined, without a warning.

## Scene

### Terrain

- Rays meet vanilla's own vertices, in the buffers that vanilla has uploaded them to. `VulkanConstMixin` adds what acceleration structures need to those buffers. The upper bytes of a vertex' light are 0 in vanilla; `LightWord` uses them.
- Vertices don't say which block they belong to. `SectionMaterialRecorder` therefore counts them on the mesh worker, before and after each block. It only watches calls, as Fabric's renderer API redirects them.
- **Faces in one place**: Vanilla draws the tinted grass on a block's side as a second quad in the place of the dirt, and the later one wins. To a ray both are equally far away, and the BVH decided which one it met. `OverlayMesher` lifts the second one by half a millimetre. `DynamicScene` does so for entities and items.
- **Joined faces** (`GreedyMesh`) save memory: 60 MiB and no time when they were built, see [Limitations](limitations.md). The cutout layer is left out. A ray has to look for a hole in each leaf that it crosses, and finding the leaf's block in the face map first slowed down every pass.
- **Trimmed plants** (`CutoutTrimmer`): a ray returns to the shader for every cutout quad that it meets, which takes most of its time among plants. The box of a dandelion covers 21 % of its texture. Waving quads lose as much on the left as on the right: the back of a plant shows its texture the other way around, and two sides of different width bend a few millimetres apart, enough for one to keep all light from the other.
- **Diagonals**: a quad isn't flat once wind has moved its corners. Quads with the same corners are split along the same diagonal, or the two sides of a plant come apart in the middle.
- **Releases**: vanilla frees vertices that a BLAS still points to. `SectionBlasManager` hears of it before, and handles all releases before the TLAS of a frame is built.
- **Stale meshes**: vanilla puts a finished mesh to use even if its section has moved on meanwhile, which left pieces of a landscape in the sky after a teleport. `StagedSectionMesh` drops those, also while Sunflower is off.
- **Out of view**: reflections and shadows need what vanilla doesn't look at. `SectionCompileScheduler` has vanilla compile sections behind the camera, and `LevelExtractorMixin` adds entities and block entities that vanilla culls.
- **Resource reloads** make new models and only mark sections for recompiling. Whatever keeps sprites has to check for it (`DistantMaterials.isCurrent`).

### Distant Terrain

Voxy's storage companion keeps the voxels. One worker reads them, another makes meshes.

- **Handoff**: only sections without a BLAS of full detail show distant terrain. One chunk ahead of vanilla's view, tiles are split into sections for that. A section whose last block is taken away still counts as there, or its old distant mesh would come back.
- **From the save**: `SavedChunks` has the server's own `ChunkMap` read the chunks. Voxy's importer passes over chunks without light and never ends after a broken one. One tile is asked for at a time, as the server writes nothing while a chunk waits to be read.
- **Shapes** come from the block's model and collision shape (`DistantShape`), not from a list. Crossed quads of grass and flowers would cost many rays for little. They only color the ground instead (`DistantCover`), or a field of lavender would turn green where full detail ends.
- **Leaves** are solid, as canopies are hollow here and the sky behind them would show.
- **Side of a grass block**: one quad, whose texture has grass of one bright green. A bit in the light word has `addFringe` show the block's top there.

### Entities, Particles and Hands

- Everything that vanilla submits goes to `DynamicCaptureCollector`, which makes triangles of it right away and passes text, outlines and cracks on to vanilla.
- **Layers** that vanilla draws over each other in one plane are lifted 0.15 mm apart, and 0.01 mm on the hands.
- **Motion** comes from last frame's vertices, by entity id or block position. Particles have no id. `ParticleMotion` finds them by their place in vanilla's order.
- Previous positions are relative to the previous camera. `FrameUniforms` and `DynamicScene` each remember it, and only `SunflowerRenderer.resetHistory` clears them, together.

### Emitters

`LightGrid` has all emissive blocks within 128 blocks of the camera (64 up and down), in cells of 8³ blocks. A background thread builds it anew when emitters change or the camera has moved 8 blocks.

- Drawing a light takes constant time and knows its exact probability, whether there is one torch or a lake of lava: cells have alias tables of clusters of 4³ blocks, by power over squared distance.
- Reservoirs remember a light by a key made from its block's position, which survives a new grid. Bit 31 belongs to RTXDI, bit 30 to held lights and entities.
- The lights of entities keep their slots for as long as they exist, for the same reason.
- `BlockEmitters` lists vanilla's lights. What mods add gets its color from the bright texels of its model (`TextureGlow`).

### Materials

- `materials/*.properties` list what vanilla's blocks, items and entities are made of. `ModMaterials` guesses for those of mods, from their sounds and words in their names. It only picks materials whose formulas suit any color. What is `Unknown` looks matte and glows by its light level.
- The formulas and constants are those of Complementary Shaders' Integrated PBR+ (`material/ipbr`).
- Glass and ice are known by the tags that mods use, and plants of mods by their sound and shape, as many extend no class of vanilla's.

## Light

All light is linear and divided by π throughout, so that `color × light` is what leaves a surface. Formulas for the sky and the fog are Complementary's and work on gamma-encoded colors until their end.

### History

- **Jitter** only moves the camera rays. Matrices and motion vectors know nothing of it, and vanilla gets the depth in the middle of each pixel (`steadyDepth`), as its overlays would flicker otherwise.
- View bobbing, hurt tilt and nausea are in vanilla's projection matrix. `CameraView` takes them out of it, as NRD wants a camera that only turns and moves.
- `FrameView.hasHistory` is off for a frame after anything that makes two pictures incomparable: another `PictureSettings`, a teleport of 32 blocks, a turn of 90°, a jump of the clock. `FrameView.newMedium` only ends what is averaged as a picture, as the light on the surfaces is the same below water.

### Emissive Light

NVIDIA's RTXDI shares lights between frames and pixels (ReSTIR DI): `restir_di_temporal_pass.slang` picks between 12 random lights and last frame's, `restir_di_spatial_pass.slang` between that and two neighbours'. `restir_di_bridge.slang` is our side of it.

- **Last frame counts for one frame**, not 20 as in RTXDI's sample. With that, surfaces beside lamps come out darker than without any reuse.
- **No permutation sampling**: looking a surface's past up at a neighbour's place found four times as many hidden lights, which show as dark specks, and nothing got smoother.
- **Pairwise bias correction** takes 0.04 ms more than RTXDI's basic one, and slightly fewer pixels flicker on a walk. 4 neighbours in place of 2 took 0.3 ms more and changed nothing.
- **Hidden lights don't come back.** Keeping them makes the picture 2 to 4 PQ steps brighter, but it flickers more.
- **Shadow rays end at the cube around what glows in a block**, so that lamps don't stand in their own light. Texels that glow get no light from others, as a torch is at no distance from its own flame.
- **Light grows no brighter within half a block** (a whole one for the held light). Walls of a tunnel and the block that is being mined are that close all the time, and turned white.

### Light Changes

The denoiser averages about a second. Without help, a broken lamp would fade and a new one would take as long to arrive. Three steps tell it where to forget, after the gradients and the confidence inputs of NVIDIA's RTXDI, in code of our own: one pixel of every 3×3 keeps the emitter that lit it (`LIGHT_SAMPLE`), the next frame lights the same surface with the same emitter again (`light_change_pass.slang`), and the difference becomes a confidence per 12×12 pixels (`light_confidence_pass.slang`).

- The comparison leaves out the angle of the surface, as each frame's jittered ray meets another texel's normal.
- New lamps can't show that way. `LightGrid` marks emitters that the grid before didn't have.
- The reservoirs get the confidence too. A pick that says "nothing here" would hold a new lamp back.

### Indirect Light

`gi_diffuse_pass.slang` and `gi_specular_pass.slang` trace a ray from each pixel and follow it as a path tracer does (`light_path.slang`), over `lightBounces` surfaces, 2 by default as in Cyberpunk 2077. What would arrive over more is missing.

- **Glow**: diffuse rays ignore that of emissive blocks, as ReSTIR has their light already. Reflected rays see it on smooth surfaces, and ReSTIR has the highlights on rough ones. `directSpecularShare` fades between the two.
- **The sky** only counts on surfaces that have some sky light. Underground, a ray that leaves the world has found a chunk that isn't loaded.
- **Without the surface's color**: both images hold light before color and reflectance, so that the denoiser doesn't blur textures. `composite_pass.slang` multiplies them in.
- **Several paths** per pixel, which only the photo mode asks for, get a dispatch each. A loop in the shader made a single ray take 2.5 ms instead of 2.0 ms (1331×749 traced, RX 9060 XT, Mosslorn).

**ReSTIR PT** (`restirPt`) shares paths between pixels instead, with the shaders of RTXDI.

- **Blue noise**: a path starts in a direction of the same spatiotemporal blue noise as all other rays, packed into RTXDI's seed. With RTXDI's white noise, a street by day has more than twice as many blotches after RELAX.
- **History of one frame**, not 8 as in RTXDI's sample. A bright sample that stays is what the denoiser takes for the light itself: with 8 there are three quarters more blotches on a walk.
- **Paths that a pixel can't join** stay with theirs. Tracing them again takes 1.3 to 2 ms, and the picture isn't calmer for it.
- **Rough reflections** come from the same paths (`sharedSpecularShare`). Smooth ones have no use for what a neighbour mirrors.

### Denoising

NRD's RELAX smooths diffuse light and reflections, and SIGMA the shadow of the sun. Two more instances of RELAX have the light on water and glass and in what they mirror, whose surfaces aren't those of the G-buffer.

- **Plants** take light as if they faced up. NRD would take blades at the same height for one plane however far apart they stand, so it gets the triangle's normal (`swapPlantNormals`).
- **No diffuse prepass**: its blur of 30 pixels softens the shadows of lamps and spreads light between platforms at the same height.
- **No firefly filter**: most indirect light in a room comes with the few rays that find a window. With the filter, a hall lit by lamps kept 86 % of its light and a room lit by the sun on its floor 73 %, against 95 and 90 % without. `clampRadiance` limits single rays.
- **History** is a second, and a tenth of it for the fast one that limits it. NRD counts frames, so both follow the frame rate.
- **Edges**: the jitter shows the surface in front and the one behind in turns, and distant grass is nothing but edges. RELAX dropped the history there, and a single ray decided how bright the pixel was. `history_tolerance_pass.slang` lets it keep the past at edges that stand still.
- **Edges of faces**: what is left at an edge is an average of both sides, as large as a traced pixel, and an upscaler makes saw teeth of it. `FaceLight` takes the light from further inside the face. 0.1 to 0.2 ms at 1331×749 on an RX 9060 XT.
- **Build options**: `nix/nrd.nix` sets what the settings rely on. `NrdLibrary` refuses a library that was built otherwise.

### The Sun

Its shadow ray goes to another point of the sun's disc each frame, and SIGMA blurs by the distance to the nearest blocker. That makes these the only shadow rays that look for the closest hit.

- **Leaves** let light through by the share of the beam that their texture leaves open (`foliageTransmission`). With an alpha test, moving leaves turn each small hole into a flash that SIGMA can't average.
- **Noon**: the sun then shines along the sides of leaf blocks, and wind puts a whole side into shadow in one frame and out of it in the next. Rays of such a side start 0.1 blocks away from it (`sunRayOrigin`).
- **The first channel of the shadow** tells SIGMA that its history is out of date. NRD's own packing has 0 there behind anything translucent, and the shadow of a swimmer left a trail of noise. `packSunVisibility` puts how much light arrives there.
- **Jitter**: SIGMA follows it from NRD 4.18.1 on. Its CatRom filter is off, as it overshoots next to edges, which added up to dark and bright outlines around lit grass in a still picture.
- **Waves of puddles and blocks that face away**: a ray from the side of a block that is turned away would start inside the block, where nothing stops it.

### Water and Glass

`translucency_pass.slang` lays the 8 nearest layers over each other. The G-buffer bends the camera ray at the first water, so the surface in it is the one behind the water.

- **Light on them** is found at half resolution and smoothed on its own: of the layer that shows most in each square (`layer_light_pass.slang`), and of what that mirrors (`mirror_light_pass.slang`), stored where the camera sees its image, behind the mirror. A still mirror image then keeps its history like any surface. Other layers take the nearest light that fits, and vanilla's levels where none does.
- **Light in a mirror** comes from the picture itself where the mirrored place is in it. So it has the same shadows, and is as calm.
- **Motion** in the picture is that of the layer that shows most, for a bright reflection that of the mirrored place. Lighting and NRD keep that of the surface behind.
- **Bent sunlight**: below water the way to the sun has a corner at the surface, which takes three rays. They need registers for every pixel, hence the pass of its own. Where the second one is blocked, another straight look tells whether the point is in water at all, as the first looks through solid blocks and finds the river above a cave.
- **Water's color** follows glTF's attenuation, but all colors fade alike after 8 blocks. With the formula alone nothing but blue would be left deep down.
- **Caustics** are drawn once per frame for a tile, at 5 depths (`caustics_pass.slang`). Only what the camera sees and the air look them up. The average has to do for all other light, as it has no noise.
- **Falling water and foam** are as in Complementary: water like any other, and foam only at the shore. Vanilla leaves out the surface of water below a fall, and one would look into that hole, so `FluidRendererMixin` adds it.
- **Wakes** run by the wave equation on a square around the camera (`wake_step_pass.slang`), all of it at the height of the water that something last moved through.

### Sky and Clouds

- **Half of a surface's light from the sky is the same from all sides**, and half is the sky as it looks. At noon and in rain the sky is so even that no step of a cliff would be seen otherwise. More light comes from north and south than from east and west, as vanilla shades blocks.
- **Lightning** takes the place of the sun for its flash, so shadows, highlights and indirect light need no code of their own.
- **Night vision** is only on what the camera sees, not in the light that surfaces pass on. Metals mirror it from all around, or they would stay dark between bright walls.
- **Clouds** take a march per pixel and average them in an image of their own (`camera_clouds_pass.slang`), a quarter of the pixels each frame. A thread has a whole block of 2×2: with one per pixel, three of four lanes would wait for the marching one. Near clouds have no single distance, so fewer marches of the past count there. A half float cuts off the bits that it can't hold, which darkened the average by 1 %, hence `roundToHalf`.
- **Shadows of clouds** use the two largest octaves of their noise only. A single point of all four puts blotches a few blocks wide on the ground.
- **Skies of mods** (`ModSky`): mods draw theirs at the start of vanilla's main pass, when the traced picture is there already. That stays hidden and only tells that the next frame should let them draw into an image before. Mirrors look it up in a cube around the camera, one side of which is drawn per frame.

- **Dark nights** (`darkenNight`) scale the finished colors of the palette, so that land, clouds, haze and water stay in proportion. What doesn't come from the palette takes `SkyPalette.nightLight` itself: nebulae, shafts, and the least light of dark rooms (`minLight`), which else shone out of every unlit house. That one counts only as far as the camera is under the open sky, as caves look the same at any time.

### Air

Haze and fog have a closed form (`fog.slang`). Shafts and the glow around lamps come from a grid before the camera, 8×8 pixels by 64 slices, which `air_light_pass.slang` fills and `volumetric_pass.slang` adds up.

- **A grid and not pixels**: a cell's average comes from where its part of the world was. An average of finished pixels would need one distance for all light along a ray, and left trails and grain at edges.
- **No light from behind a surface**: cells are larger than walls are thick, and the one behind a roof is blended into what is seen of the roof. Each sample therefore lies on a camera ray before it hits anything. Otherwise lamps shine through roofs (`glowUnderRoof`).
- **Nothing that depends on the view** is in the grid, so it stays valid when the camera enters water.
- **Glow is stored to the fourth power** of how bright it looks, as noise has to be averaged before the root. The root makes even the last of a glow visible, so it fades to nothing 16 blocks away.
- **Many lamps** never get brighter than one of them up close (`glowAlong`). The blocks of a lava ocean would add up to several times that.
- **Cells that nobody sees** trace nothing (`air_reach_pass.slang`), which more than halves the cost.
- **Rain and snow** come after TAA or the upscaler. A streak is somewhere else in every frame, and whatever averages frames takes it for noise and leaves a sixth of it or less.

## Picture

### Anti-Aliasing and Upscaling

`TemporalAntiAliasingPass` averages up to 24 frames, unless an upscaler takes its place. An `Upscaling` is one vendor's: FSR 4, FSR 3.1, DLSS and DLSS Ray Reconstruction.

- **Exposure**: vendors get light before eye adaptation and measure it themselves. FSR 4 takes light of unknown brightness for darker than it is and shimmers more in motion.
- **Textures** are filtered for the pixels of the finished picture. For the traced ones, bark and dirt turned into plain colors a few dozen blocks away. In the `upscaling` test, FSR 4 at Performance comes 4.19 of 255 close to a long exposure instead of 4.51, and FSR 3.1 3.07 instead of 3.75. Another mip level of detail, as AMD and NVIDIA recommend, came no closer in seven places and flickered more.
- **Ray Reconstruction** takes the noise out of the light too, so RELAX and SIGMA rest for the surfaces behind the picture, and `FaceLight` as well. Water, mirrors and hands keep theirs, as a pixel has room for one surface. `reconstruction_guides_pass.slang` tells it about the surfaces.

### Post-Processing

- **Eye adaptation** moves towards how bright such surroundings usually are, by sun, rain, sky light and dimension (`usualBrightness`). These values were measured in pictures that looked right. Without them nights turn gray. What `nightBrightness` takes from the night counts as usual, or the exposure would give it back.
- **Bloom** starts from pictures whose edges are smooth, while the depth is that of this frame's jittered point. `EdgeDistances` tells from a pixel's color how much of it belongs to which side.
- The picture stays in FP16 with light above white until display mapping, on every display.

### Photo Mode

- It pauses the world, including what vanilla moves by the computer's clock. Time and weather are set where the client keeps those of the world, so that everything follows, and given back before the world ticks again.
- `LongExposure` starts over with anything that changes, also with sections and textures that still load (`Scene.revision`).
- **Denoised frames come first, raw ones after that.** Denoisers, reuse in ReSTIR and `FaceLight` are smooth but not quite right, which doesn't average out. Half of the picture is raw after about 350 raw frames and 97 % after 2000.
- Water and glass keep their denoisers even then, as they are blended gamma-encoded, where noise makes the average darker.
- Lens and jitter share one R4 sequence, which covers both evenly however many frames there are.

## Output

### Frame Warp

Like NVIDIA's Reflex 2: the GPU traces, the CPU waits for it and looks at the mouse again, and the finished picture turns to where that points by now (`FrameWarp`, `frame_warp_pass.slang`).

- **The early submit** uses a timeline semaphore of its own. Vanilla's rings of command pools and deferred destruction don't move on, as it is the same frame to them.
- **The mouse** is only peeked at, in `MouseHandler` and SDL's queue. Vanilla applies the same movement before the next frame, so nothing is turned twice.
- **Margin**: more is traced on all sides, a whole number of pixels, so a picture that isn't turned is cut out exactly. It is there whenever the setting is on, as new images for every opened screen would cost more than the margin. It isn't traced while the camera can't turn.
- **Lead**: the frame is traced ahead of a turning camera. Motion vectors know that view, so a wrong guess only costs some edge.
- **Only rotation**: the eye stays, so no surface gets in front of another.
- **Vanilla's overlays** have uploaded their vertices before, so `FrameWarp` replaces the projection for them.

### Hands

They are traced and lit by the world, but are a layer over the finished picture (`HandLayerPass`). The warp and generated frames need what is behind them, and would turn them with the world.

- **Placement**: shrunk to 0.3 around the eye they look the same and never reach into a wall. Vanilla's own field of view for them is applied to the finished vertices. Their instance masks are their own, and no ray of the world meets them.
- **Light**: 512 rays from the camera into nine spherical harmonics (`hand_light_pass.slang`). Directions and random numbers are the same in every frame, as no denoiser smooths this.
- **Glow**: bloom runs before the hands exist, so a held light has one of its own.
- **Maps and names** on them stay vanilla's, from the same submission.

### Generated Frames

A `FrameGeneration` makes pictures between two traced ones: FSR makes one, DLSS up to three. AMD's and NVIDIA's own presenting isn't used. `FramePresenter` and `FramePacer` show the pictures in even steps, on vanilla's swapchain.

- **Warp first, then generate**: a generated picture lies between two that the display shows. `generation_world_pass.slang` leads motion vectors through the turns of both frames.
- **The world picture** is what the generator moves: the main target at the head of `render3dHud`. What is drawn later stays in place, and the generator finds it by the difference to the finished frame.
- **One thread at a time** may use a queue or a swapchain. `FramePresenter.exclusively` is the lock, for vanilla's submissions too. While the pacer has pictures to show, whoever acquires polls instead of waiting, as the pacer is what frees images.
- **Swapchain images**: twice the multiplier above the surface's minimum, or as many as there are. An RTX 5080 has at most 8 on Wayland, too few at 4x, where a frame waits for images of the one before.

### HDR

Vanilla draws its overlays and the HUD onto its 8-bit target in HDR too. That target gets a backdrop of the picture, and `hdr_present_pass.slang` puts the difference between the picture and its backdrop on top wherever nothing opaque covers it.

- The display's format follows the surface: HDR10, or else scRGB. Vanilla makes a new swapchain when `isSuboptimal` says so, which is how a changed setting gets there.
- The curve is that of SDR up to middle gray, with a longer shoulder.
- Frame generators get their pictures as the display does. NVIDIA rules out scRGB.
- The world border's warning darkens light above white, so `HudMixin` takes it from vanilla.

## Vendors' Libraries

No C of ours: Java calls them through `java.lang.foreign`, and the offsets of their structs are constants named after the C fields. `nix/natives.nix` builds one folder per system, and fails if a library lacks a function that Java looks up.

- **Linux**: compiled with Zig for glibc 2.28 with its own C++ library, as GCC ties them to the newer ones of nixpkgs. NGX needs the system's `libstdc++`.
- **FSR 4** comes from [fsr4up-vk](https://github.com/auz466/fsr4up-vk) and [fsr4fg-vk](https://github.com/auz466/fsr4fg-vk), which answer AMD's API with the shaders and network data of AMD's Windows DLL. `nix/linux/fsr4_spirv.py` changes what Vulkan's validation turns down on Mesa.
- **FSR 3.1** is AMD's source of SDK 1.1.4, the last with a Vulkan backend. `nix/linux/fsr3/linux.patch` fixes four faults of it. It destroys image views that the GPU may still read, so it gets a `vkDestroyImageView` of ours that waits.
- **DLSS** is called through NGX without Streamline. NVIDIA ships NGX's entry points as a static library, which `nix/linux/ngx.nix` links into a shared one, unchanged.
- **NGX and the JVM**: the driver looks up which file its caller lies in and brings the game down if there is none, as with the code that the JVM generates. Setup calls go through LWJGL's libffi, on a thread with more than the megabyte of stack that Java's have (`NgxSetupCall`).
- **NGX's extensions** are a fixed list, as it can only be asked once vanilla has made the device. `Ngx` logs what it would have wanted besides.
- **One that fails** stays off and says why (`whyNot`). Nothing else takes its place.

## Mixins

Each lies in the package of the class that it changes, without the leading `net.minecraft` or `com.mojang`, and says in its Javadoc why vanilla has to change there. Three things are easy to miss:

- Mods draw in Fabric's `START_MAIN`, before vanilla's terrain, and would cover the traced picture. An empty scissor hides that until the first terrain group (`LevelRendererMixin`, `ChunkSectionsToRenderMixin`).
- `GameRendererMixin` takes vanilla's projection after bobbing and tilt are in it.
- Whoever opens a save waits until distant terrain has closed its files in there (`LevelStorageSourceMixin`).
