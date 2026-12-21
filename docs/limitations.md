# Current Limitations

## Fix priorities

Issues are sorted by impact on the affected player, then by estimated effort to fix and verify.
**Easy** means a local change, **Moderate** spans several paths or scenes, and **Hard** involves GPU debugging,
changes across the renderer or work with an external library.

[High](#high) · [Medium](#medium) · [Low](#low) · [Verification gaps](#verification-gaps) · [Measurements](#memory--performance)

### High

| Difficulty | What blocks a feature or disrupts play | First step |
| --- | --- | --- |
| Moderate | [Older Linux systems](#jars-with-libraries) can fail to load NRD or FSR. | Check the failing library’s symbol versions before changing the build baseline. |
| Hard | [FSR frame generation](#fsr-frame-generation) rebuilds its context when the picture size changes. | Time context creation separately from swapchain recreation. |

### Medium

| Difficulty | Visible errors or recurring performance costs |
| --- | --- |
| Easy | [NGX on NixOS](#dlss-never-run) can miss the driver library in the development shell. |
| Moderate | [Dimensions without a skybox](#world-geometry-and-atmosphere) inherit Nether lighting and fog. |
| Moderate | [Material and glow guesses](#materials-and-emitters) can fail on some resource packs. |
| Moderate | [HDR highlights](#hdr-output-experimental) may show through outlines that leave alpha unchanged. |
| Moderate | [FSR upscaling](#fsr-4-upscaling) can magnify noise and leave coarse edges around vanilla draws. |
| Moderate | [Dynamic textures](#dynamic-geometry-and-frame-costs) turn white after the descriptor limit. |
| Hard | [Off-screen block entities and modded models](#world-geometry-and-atmosphere) can disappear from shadows or the traced scene. |
| Hard | [Underwater shadows](#materials-and-emitters) can stretch at low sun. |
| Hard | [Thin layers and moving reflections](#motion-and-reprojection) can smear or break up with TAA, upscaling or frame generation. |
| Hard | [Hand lighting](#hands-and-denoising) misses local shadows and sharp reflections. Hands and outlines can drift in [generated frames](#fsr-frame-generation). |
| Hard | [Fast turns](#frame-warp) expose guessed edges. A wider margin traces more pixels. |
| Hard | [Frame images](#dynamic-geometry-and-frame-costs), [fog](#fog--volumetrics) and [denoisers](#hands-and-denoising) consume substantial GPU memory. |
| Hard | [Terrain, moving geometry and water](#dynamic-geometry-and-frame-costs) add work as scene complexity and water coverage grow. |

### Low

| Difficulty | Local artifacts and smaller gaps |
| --- | --- |
| Easy | [Bright colors can shift hue](#weather-and-color). The existing control affects the whole picture. |
| Moderate | [Smoke and beams can jump](#fog--volumetrics) when time wraps. |
| Moderate | [Fine details shimmer or soften](#anti-aliasing), especially stars, flames and [backlit foliage](#hands-and-denoising). |
| Moderate | [Fog, shafts and clouds](#fog--volumetrics) lose detail or lag behind motion. |
| Moderate | [Wind, puddles and foliage shadows](#weather-and-color) disagree about what moves or stays dry. |
| Moderate | [Sky color](#world-geometry-and-atmosphere) and [exposure](#weather-and-color) miss differences between places and times of day. |
| Moderate | [The dragon’s death effect](#world-geometry-and-atmosphere) lacks the vanilla dissolve. Sign text and name tags ignore traced lighting. |
| Hard | [Moving entities and small emitters](#materials-and-emitters) have limited light and shadow coverage. |
| Hard | [Dense smoke and stacked glass](#world-geometry-and-atmosphere) can exceed the translucent layer limit. |

### Verification gaps

These are estimates for **checking** a risk. A missing test does not establish a defect.

| Impact if broken | Difficulty | What still needs checking |
| --- | --- | --- |
| Critical | Hard | [Vertex buffer lifetime](#validation-and-test-coverage) when vanilla releases a mesh. Synchronization validation misses raw device-address reads. |
| Critical | Hard | [FSR 3.1 image-view lifetime on Windows](#fsr-31). The Linux fix concerns a different SDK. |
| High | Moderate | [Live resize](#window-and-pipeline-lifetime). Compare the first oversized frame with and without Sunflower. |
| High | Moderate | [Windows startup](#windows-never-run), native library loading and the first rendered frame on a Windows machine. |
| High | Moderate | [Portal travel, modded worlds and fast movement](#validation-and-test-coverage), including view bobbing. |
| High | Moderate | [Mosslorn flight stutters](#distant-terrain-and-frame-times) after light grid pooling. Match slow frames to GC events on both routes. |
| High | Moderate | [Peak memory and frame times](#distant-terrain) with a populated 256-chunk cache, including multiplayer and the Nether. |
| High | Hard | [DLSS](#dlss-never-run) initialization, jitter, motion vectors and presentation on supported NVIDIA hardware. |
| Medium | Moderate | [FSR 4](#fsr-4-upscaling) in difficult scenes, [FSR 3.1](#fsr-31) on other GPUs and [frame generation](#fsr-frame-generation) with particles and menus. |
| Medium | Hard | [HDR and scRGB](#hdr-output-experimental) on real displays, [frame pacing](#fsr-frame-generation) with variable refresh and [mouse latency](#frame-warp). |
| Low | Easy | [REBLUR time and memory](#hands-and-denoising) compared with RELAX in the same scene, and [light grid cost](#dynamic-geometry-and-frame-costs) over lava lakes. |

[Redistribution restrictions](#jars-with-libraries), [hardware requirements](#device-support) and vendor support limits
constrain where Sunflower can ship or run. The detailed notes below follow the frame, with past performance comparisons kept together.

## Missing World Elements

### Distant terrain

- **Storage and range**. Experimental distant terrain uses Voxy 0.2.21-beta. In the Nether the border fog reaches full opacity at the smaller of the render distance and 256 blocks, using the greater of horizontal distance and vertical offset. Terrain comes from chunks the client has received. Distant Terrain Radius stops at 256 chunks (the 4096-block ray limit). Larger populated areas require more memory and take longer to load. The platform jars omit Voxy. Players need the [locally built storage companion](development.md#distant-terrain).

  **Memory and loading**. Splitting tiles one chunk ahead of full detail puts more instances in the TLAS. The mesh buffer pool holds up to 32 MiB of idle heap buffers per world, up to 24 MiB for 168 KiB pages and 8 MiB for smaller ends of meshes. Pending meshes can use more. Large tiles still need contiguous arrays for face maps and material references and a contiguous GPU upload slice. The TLAS caches three block coordinates and a layer count per reserved instance in each in-flight slot. Up to eight mesh jobs can wait for builds. Old GPU buffers can remain live until deferred destruction. Peak memory hasn't been measured. Neither [measured Mosslorn flight](#distant-terrain-and-frame-times) forces a split after `043d738`. A teleport or a fast enough flight can still force a split on the render thread when full detail reaches a whole tile. After a resource reload, distant tiles are missing until the worker reads and meshes them again and the render thread finishes their builds, nearest first.

  **Geometry and coverage**. Unexplored areas stay empty. The mesher uses vertical bounds and face coverage, with one sprite per side. Stairs can become boxes, thin shapes can disappear, and connected textures and flowing fluids lose detail. Biome tints come from each block's own tint sources at its voxel's biome, without the blending between biomes that full detail has, and a block with several tints uses the first source that provides a color. Below the surface, dimensions with sky light keep only what the sky lights, and those without mesh every exposed face down to the bottom of the world, sealed caves included, which hasn't been timed. Gaps can appear before Voxy has saved or loaded an area. Changing voxel size can shift the silhouette. Linux singleplayer coverage on a Radeon RX 9060 XT includes the forest and [Mosslorn flights](#distant-terrain-and-frame-times). Multiplayer and Windows are untested. There is no full-cache timing at the largest radius.

### World geometry and atmosphere

- **Ender dragon**. The traced material path has no equivalent of vanilla’s two-texture death dissolve. The exact appearance during the fight needs a comparison.
- **Off-screen block entities**. Vanilla extracts ordinary block entities from visible sections and handles globally rendered ones separately. A chest or banner outside the extracted set cannot cast a traced shadow into view.
- **Modded moving blocks**. Moving blocks use vanilla’s moving block geometry. A renderer that supplies extra geometry outside the captured submissions may lose those parts or draw them as overlays. Compatibility depends on the mod.
- **Text overlays**. Vanilla draws submitted sign text and name tags after the traced world. They miss traced shadows and the tint of intervening traced glass.
- **Overworld lighting**. The sky palette uses the sun’s height for both dawn and dusk. The direction of light still changes. Cloud lighting does not trace terrain shadows at each cloud sample.
- **Sky and altitude**. The Overworld sky has no atmospheric model for changing elevation. Camera height still affects cave shading, haze and the view through clouds.
- **Dimensions and camera effects**. A dimension with no skybox follows the Nether path. Sunflower does not darken the view as the camera falls into the void.
- **Translucent layers**. `LayerStack` keeps the nearest eight hits. A pixel gets at most three reflection rays, spent only on layers whose visible reflection exceeds the threshold. Other layers use the sky approximation.

## Anti-Aliasing

- **A softer picture**. TAA and FXAA can soften distant textures. Neither runs on an upscaled picture. If sharpening is enabled, its strength doubles for native TAA. Upscaled pictures still get the base sharpening.
- **Motion and newly visible edges**. TAA tightens its history clamp as motion reaches eight pixels per frame. Where it rejects history, only the current frame and any enabled FXAA remain.
- **Tiny lights can shimmer**. At low traced resolutions a camera ray can miss a whole flame. Distant light bokeh widens the glow of the emissive texels the camera sees.
- **Stars in motion**: Overworld stars have softer edges where a pixel straddles two star cells. The filter covers at most one cell in width, so stars can still shimmer near the horizon at low traced resolutions. The End and the specks inside nebulae still use point samples. The cost of the filter hasn't been timed.
- **Water and glass**. The reflected distance models camera motion in a local mirror. Waves change the mirror between frames and a reflected mob can move independently. Those changes and reflections of the sky can still soften in motion.
- **Overlays**. Vanilla text, outlines and HUD elements are drawn after Sunflower’s TAA and FXAA.

## Fog & Volumetrics

- **Light in the air lags**. The air grid averages up to 32 frames for glow and 16 for shafts. Newly revealed cells use four initial samples. A moving shadow or lamp can take time to settle.
- **Soft shafts**. One column covers 8×8 traced pixels. The 64 slices span 188 blocks with quadratic spacing, so the farthest slice is nearly six blocks deep. Thin shafts can merge.
- **Shafts through foliage**. Leaves let through the open share of a column's footprint, up to three texels across, and successive layers count as independent, so narrow beams soften and holes that line up in stacked leaves are missed. Moving silhouettes and gaps between whole quads still flicker. In the 1280×720 `canopy` test on a Radeon RX 9060 XT, the mean absolute change per color channel between successive pictures of the wall in the volumetrics debug view fell from 1.28 to 0.41 on a 0–255 scale when this came in, at the same mean brightness.
- **Air grid memory**. `FrameTargets` keeps two RGBA16F sunlight volumes when the grid runs and two more for colored glow when enabled. That costs 16 or 32 bytes per cell respectively, excluding the two column images. The Nether storm alone needs no grid.
- **Light in reflections**. Reflected rays include distance fog and storm haze but skip volumetric shafts and beams. Reflected translucent layers use local sky and block light without their own shadow rays or further reflections. Motion and denoising follow the opaque hit behind those layers. Diffuse and cache rays skip translucent surfaces and use separate distance haze in the Nether.
- **One medium per view**. Fog uses the camera’s medium. It does not divide a ray at each water surface and integrate the air and water segments separately.
- **Volumetrics know one depth per pixel**: They are marched for every other pixel of every other row, so thin things like distant grass may take the volumetrics of the nearest depth nearby.
- **Cave fog**. `sky_palette_pass.slang` uses camera sky light and depth below Y = 61.9. A cave high in a mountain or a tunnel seen from outside can lack cave fog.
- **Cloud history**. Each pixel keeps up to 16 samples. With valid history, one pixel per 2×2 block gets a new march per frame. Newly visible pixels get several marches at once. Motion, depth and lighting changes can shorten history, so there is no fixed settling time.
- **Cloud shadows**. The shader samples density at the middle of the layer, ignores fine octaves and limits shadow strength to 70 %. Shadows fade out as the light drops to about 6° above the horizon. Alignment with visible clouds still needs a paired image check.
- **Clouds drift as one**: The wind moves the finer octaves of their noise more slowly than the largest one, which the average over time follows. That smooths their finest wisps at low frame rates.
- **Canopy detection**. `LightshaftSense` samples the motion-blocking heightmap. It does not evaluate how much light the material overhead transmits, so glass and opaque roofs can look alike to it.
- **Smoke loses fine detail**. The shader fades each noise octave towards its mean as the sampled segment gets longer than the feature it represents. This limits flicker in flight at the expense of distant wisps.
- **Colored light fog**. The air pass samples block emitters and traces shadows instead of propagating light around corners. It skips held and entity lights. Dense lava and moving shadows need comparison with a reference view.
- **Animation and coordinate wraps**. Smoke, storms and End beams use a clock that wraps after 72,000 game ticks, an hour at 20 ticks per second. Horizontal world coordinates wrap every 64,000 blocks starting at ±32,000. Whether a seam is visible depends on the noise function and the scene.

## Lighting & Shading

### Indirect light and history

- **Light balance**. Where traced light is unavailable, the renderer estimates sky and block light from vanilla light levels. The block light estimate uses a single warm tint, so it loses the color of individual lamps.
- **Coarse lighting cells**. The finest cells are a quarter block across where the camera samples them densely enough. More distant cells reach two blocks across. Thin shadows and bright spots smaller than a cell can still show steps in reflections. Short diffuse rays keep the cell average where the hit is hidden, off screen or too far from a matching camera sample. Finer cells and overlaps between levels compete for the same 524,288 slots.
- **Cold cache cells**. Diffuse reuse can start from the first sample. Other paths such as the final bounce in `light_path.slang` require 16 samples before trusting a cell. Until then they use fallback lighting. A turn can expose surfaces that have received few rays. The time to settle varies with coverage.
- **Bounced light can linger** after a lamp is broken or a shadow moves. The radiance cache averages the samples it receives. Surfaces that light one another pass the old light on until it fades, especially where few rays reach them.
- **Missed light changes**. The change pass checks a previously selected light and looks for newly picked emitters. Opening a door may expose a lamp that no pixel kept. `isNewEmitter` recognizes block and held lights but excludes entity keys, so a newly glowing entity can take longer to settle.
- **Carried lights**. Motion changes the sampled contribution of a carried light, which can lower history confidence. The effect on visible noise depends on movement and frame rate.
- **Moving surfaces**. The cache skips dynamic hits. A ray can still shade an entity directly, but for further bounces it looks for a warm cell up to three blocks below it and otherwise uses fallback lighting.

### Materials and emitters

- **Relief never catches light from behind its face**: Raised edges of a texture only turn towards lights that the block's own face can see, so a wall at a grazing angle to the sun loses the lit edges just as the sun passes behind it.
- **Materials from texture colors**. Integrated PBR+ uses material IDs and color rules. Packs that change the colors can make unexpected texels shine or glow. Sunflower does not read LabPBR maps. Unrecognized materials use fallback shading.
- **Which texels glow is a guess**: Bright texels of light-emitting blocks without a material glow, dark ones don't, which also lights up pale parts that shouldn't.
- **Light on water and glass**. The radiance cache averages lamp and bounced light over cells a quarter block to two blocks wide. Water seen from the air also samples sunlight along the underwater segment. The sun ray starts there without bending at the surface, so low-angle shadows can stretch. Held light follows a separate unshadowed path. Small changes in visibility can take time to settle.
- **Shadow edges**. ReSTIR reuses samples from nearby pixels and frames whose lights may have different visibility. A final shadow ray tests the selected sample. Moving edges can still darken or trail. The temporal confidence cap of 20 is not a fixed delay in frames.
- **Vanilla light beyond the grid**. The grid spans 256×128×256 blocks around its build center. Grid coverage fades to vanilla block lighting over the last 16 blocks at each edge. The center follows the camera asynchronously, so the boundary is not a fixed distance from the player.
- **Entity light budget**. Up to 31 candidates within 64 blocks share the available slots, including explosions. Selection favors stronger nearby lights. Many entity types have no dedicated light, but fire, held items and the glowing effect can still give them one.

### Hands and denoising

- **Hands in the world**. World shadow and reflection rays exclude the dedicated hand masks. They can see the player model instead. Held light originates from an offset near the eye rather than the emitting texel of the item.
- **Hand lighting**. Each hand samples the same nine lighting coefficients per color at the camera. The result depends on the surface normal but cannot reproduce a shadow crossing just one finger or a sharp mirror reflection. The light follows changes over time (`FOLLOW_SECONDS` is 0.15).
- **Hand edges and fog**. Traced hands use four samples per pixel and are composited after TAA, FXAA and sharpening. Under water they receive the water tint without the full fog path. Held-light glow uses a separate bloom pass when bloom is enabled.
- **Emissive blocks need a section update**. `RenderSectionMixin` queues a light scan when vanilla replaces a mesh. The scan and grid rebuild are asynchronous, so a light can arrive after its block first appears.
- **Reflections on water and glass**. The translucency pass runs outside the opaque light denoisers. TAA can smooth residual noise when enabled.
- **Foliage shadows**. Soft shadows smooth the holes in foliage textures, which cut the frame-to-frame change of brightness in a morning view of Mosslorn by 32 % below a tree and 68 % on stone steps, but only 4 % over the wider foreground. The shadow of a moving silhouette still sweeps across a surface, especially at grazing angles. The filter can soften fine leaf patterns and treats gaps in successive layers as independent. Thin leaves and grass give SIGMA little room to filter a single surface. The penumbra estimate uses the nearest blocker. Air, translucent surfaces and reflected hits do not receive the same screen-space shadow filtering.
- **Denoiser history**. RELAX and REBLUR target about half a second of history, subject to frame caps and history rejection. Lamp shadows can soften and fast changes can lag. This history length does not predict the delay of an individual pixel.
- **Denoiser availability.** The Linux and Windows jars include NRD. A missing or incompatible library leaves light noisy and sun shadows sharp. F3 reports that NRD is unavailable and System & Compatibility shows the loader error.
- **Light change detection**. At 1920×1080 (1996×1124 traced, Radeon RX 9060 XT), the [forest comparison](#lighting-and-frame-targets) records median GPU times of 0.10 ms for light changes and 0.03 ms for confidence in the morning, and 0.13 ms and 0.03 ms in rain with a torch. These are individual pass timings at `2167d11`.
- **Denoising cost**. The same comparison records 2.75 ms for denoising with REBLUR in the morning and 3.92 ms with RELAX in rain. The profiler combines light and shadow denoising. The different scenes prevent an isolated comparison of the two light denoisers.
- **REBLUR is experimental**. Both denoisers skip the diffuse prepass. With that pass enabled in REBLUR, lamp shadows can soften and light can spread across a gap between level platforms at a shallow viewing angle. The earlier comparison shows this on grass blocks, stone and oak planks with REBLUR, while the near platform stays dark with RELAX. Both methods can leave shimmer where thin foliage crosses a bright opening.
  The [separation checks](../src/gametest/java/com/synsenetwork/sunflower/gametest/LightDenoiserScenes.java) cover grass and stone with the current settings.
  With diffuse GI off they check that the foreground stays dark. With it on they compare foreground brightness between denoisers.

### Weather and color

- **Wind**. Foliage displacement fades out at 48 blocks. Waving geometry is capped at 262,144 quads. This path does not animate lava.
- **Puddles**. Roof rays ignore dynamic geometry, so passing entities do not shelter the ground. Drop rings stop at 24 blocks. Wet ground adds roof rays and noise sampling. A separate dry G-buffer pass skips this work.
- **Eye adaptation**. One exposure value follows a brightness histogram for the picture. The reference level depends on the dimension, rain, sun visibility and sky light. A dark room and a bright window in it share the same adjustment.
- **Nebulae don't color the clouds**, only the aurora does.
- **Bright colors**. Grading the channels separately can shift the hue of bright surfaces. `Keep Hues` applies to the whole picture and defaults to zero. A setting that helps flames may also change sunlit leaves.
- **Wind and self-shadowing**. Foliage sun rays see the static shadow geometry of waving plants. Opaque ground can receive the moving shadow. The difference depends on wind strength and the light direction.
- **Translucent entities**. The shadow tint filter skips dynamic translucent hits and boat water masks. Translucent parts of mobs and particles in that path cannot cast tinted shadows.

## HDR Output (experimental)

- **Headless HDR coverage**: The game test runs on gamescope's HDR10 surface, which is no display (`nix-shell --run 'RT_HDR=1 scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation -Psunflower.scenes=hdr'`). It checks the HDR10 swapchain, generated frames and the switch back to SDR. The night sky check counts pixels above paper white in the brightness view and checks the same highlights in SDR. Without HDR support, the test checks that the renderer reports why it stays in SDR. It cannot measure light from the display. There is no recorded validation of scRGB, Windows HDR or moving a window between displays.
- **Paper white and peak**. These are user settings. Surface support determines which output formats are available, without measuring panel brightness.
- **Paper white and screenshots**. Vanilla draws into an 8-bit target. The HDR pass restores the uncovered fraction of the world’s highlights from the FP16 picture. Ordinary screenshots capture the SDR composite and cannot verify the final HDR signal.
- **Overlay coverage**. `hdr_present_pass.slang` restores highlights in proportion to one minus the main target’s alpha. An RGB-only draw that leaves alpha untouched can preserve an unwanted highlight. Whether a particular outline exhibits this still needs an HDR output check.
- **Frame generation in HDR** has run with FSR 3.1 and with FSR 4 (`-Psunflower.hdrGenerator=FSR_4`, together with FSR 4 upscaling). DLSS has not. It takes two FP16 images instead of two of `RGBA8`, and one more pass that encodes the world picture.
- **Brightness view**. The debug view maps brightness relative to paper white and the configured headroom into display colors. It is not a measurement of panel luminance.

## FSR 4 Upscaling

- **Device and library support**. `FsrVersion.checkDevice` checks cooperative matrices and float8 support. The library must also offer a matching version. The available hardware tests cover a Radeon RX 9060 XT. Linux uses the independent fsr4up-vk build, Windows the SDK DLL. Neither a product name nor an extension list guarantees that a context will run.
- **FSR 4 test coverage**. Recorded runs include the daylight canal, nighttime torches in Faldokar, [Mosslorn flights](#distant-terrain-and-frame-times) and headless HDR10. Earlier still comparisons look softer at lower traced resolutions. Rain, caves, fast turns, hands and close views of water need more coverage.
- **Exposure input**. FSR 4 receives scene light before Sunflower’s eye adaptation, without a separate exposure image. The FSR 3.1 path requests automatic exposure. The effect on very bright or dark scenes needs a comparison.
- **Noise is upscaled too**: The denoisers work on fewer pixels, so their grain and lag cover more of the screen.
- **Depth stays small**: What vanilla draws on top is hidden by the traced depth stretched to the screen, whose edges are coarser than those of the picture and move with the jitter.
- **Linux driver requirements**. The Linux FSR 4 builds also require `VK_EXT_cooperative_matrix_maintenance1`. Their shaders go through [SPIR-V adjustments](../nix/linux/fsr4_spirv.py). The Windows SDK DLLs do not. FSR 3.1 has separate requirements and must be selected independently.
- **Mode and size changes**. The upscaler can need a new context after a mode or size change. Earlier 2560×1440 timings of about 1.5 ms for upscaling and 0.3 ms for TAA do not measure context creation or the total cost of rendering at different resolutions.
- **Device features**. Vulkan device creation requests the optional FSR 4 feature sets independently of the player’s setting. Only supported sets are enabled.

## FSR Frame Generation

- **Device and library support**. The [FSR 4 device checks](#fsr-4-upscaling) also apply to the FSR 4 generator, which additionally checks for 64-bit image atomics. Linux uses fsr4fg-vk and Windows uses the SDK DLL.
- **Presentation delay**. The generated frame is presented before the corresponding traced frame. Even with frame warp, the two pictures use information from the same pair of camera samples. The half-frame offset is a pacing target. It does not measure input-to-display latency.
- **Hands and HUD**. The generator receives both the world and the finished picture. It has no fresh hand or HUD sample between traced frames. Similar colors in the two inputs can make separation difficult.
- **Outlines and post effects**. Vanilla adds glowing outlines and full-screen effects after the world picture is captured. These can enter the overlay difference, so generated frames may retain traced-frame positions.
- **Warped edges**. Newly exposed areas have no matching traced motion. With warp enabled or a traced size different from the display size, `GenerationInputsPass` remaps depth and motion to display coordinates. Native unwarped generation uses the original images directly.
- **Refresh limit**. With a generated frame ready and a reported refresh rate of at least 2 Hz, the optional limiter caps traced FPS at half the refresh rate rounded down. It cannot guarantee scanout.
- **Display timing**. Headless tests measure calls to present. Physical scanout remains unmeasured. F3 tracks queue timing. Pacing on a real display with variable refresh, VSync, resizing and fullscreen changes still needs measurement.
- **Daylight canal comparison**: Stills, a flight, strafing, and turning over a canal by day, with and without upscaling and the warp. Generated pictures were sharp, with the HUD and the hand in place, and one between two frames turned 2.8° apart differed from a frame traced halfway by 3.7 of 255 on average, against 21 for either frame. Thin vines broke up into dots in a fast flight at 11 traced frames a second, where the two pictures are far apart. Headless HDR10 and pacing checks also exercise generation. Those checks do not establish image quality in rain, caves, close water, particles or menus.
- **Preparation and GPU cost**. An earlier Radeon RX 9060 XT run at 2560×1440 recorded about 2.2 ms per traced frame including input preparation and about 3 s to build 179 pipelines. That sample predates the native input bypass. Recreating the context on resize can still interrupt play. The current delay is unmeasured.
- **Swapchain capacity**. `FramePresenter.imageCount` requests the larger of vanilla’s count and the surface minimum plus four. If the surface maximum is too low, frame generation stays off and reports why.
- **A barrier after every pass**: The library for Linux lets passes that clear a tensor's border share the barrier of the pass before, which Vulkan's synchronization validation reports wherever both write the same words. Ours is built without that (`nix/linux/fsr4fg.nix`), with 177 barriers a picture instead of 89 at 2560×1440. The earlier comparison records a difference of 0.15 ms (2.09 ms instead of 1.94) and 0.02 of 75.8 traced frames per second.
- **Device features**. The optional FSR 4 frame generation set requests shader int64 and 64-bit image atomics at device creation even when generation is disabled.

## FSR 3.1

- **Linux test coverage**. The recorded daylight canal comparison uses an RX 9060 XT at 2560×1440, with upscaling at 67 %, 59 % and 50 %. Headless game tests also exercise pacing and HDR10 at 1280×720. Those runs do not establish performance or compatibility on other GPUs.
- **Patched Linux backend**. The [Linux build](../nix/linux/fsr3.nix) uses FidelityFX SDK 1.1.4 with a [local Vulkan patch](../nix/linux/fsr3/linux.patch). Test results apply to that build.
- **Image-view lifetime**. The Linux build increases `FFX_MAX_QUEUED_FRAMES` from four to eight because frame generation records twice per frame. This addresses premature image-view destruction (`VUID-vkDestroyImageView-imageView-01026`). The [Windows DLLs](../nix/windows/fsr.nix) come from SDK 2.4. Their internal retention policy is unverified. A Windows run with synchronization validation is needed to check whether the same fault exists.
- **Everything said under FSR Frame Generation** about delay, hands, pacing, and swapchain images holds for FSR 3.1's too.
- **Device features**. The optional FSR 3.1 feature set requests 16-bit floating-point shaders and subgroup size control at device creation even when FSR 3.1 is disabled.

## Windows (never run)

- **No recorded Windows run**. The Linux build packages Windows binaries and checks the expected exports. The Windows loader, Java native calls, first frame, vendor contexts and presentation remain unverified.
- **Windows runtime dependencies**. Both packaged AMD DLLs import `MSVCP140.dll`, `VCRUNTIME140.dll` and `VCRUNTIME140_1.dll`. The packaged `NRD.dll` and `nvsdk_ngx.dll` do not import those three libraries. These are import-table checks, not a launch test.
- **XeSS**. There is no XeSS integration on either platform.

## Jars with libraries

- **Redistribution**. The [README restrictions](../README.md#license) on Complementary assets apply to builds that include them. The jars also contain vendor libraries and notices under `natives/<system>/licenses`. The [native packaging rules](../nix/natives.nix) list the inputs for each platform.
- **Linux library dependencies**. In the x86-64 build from `5f57a77`, `libNRD.so` references GLIBC_2.43. The FSR 4 generator references GLIBC_2.38, the upscaler GLIBC_2.34 and FSR 3.1 GLIBC_2.29. NRD and both FSR 4 libraries also reference GLIBCXX_3.4.31. Their search paths include the Nix store. An older system may load some libraries and reject others.
- **Disk use**. The Linux and Windows jars built from `5f57a77` take about 74 and 84 MiB respectively. The game also extracts native files on first use and replaces matching files after a version change. Removing the mod does not clean up that folder.
- **x86-64 only**, and nothing for macOS.

## DLSS (never run)

- **No recorded DLSS dispatch**. The wrapper and feature libraries are packaged for both systems. The available AMD runs exercise the unsupported-device path. NGX initialization, rendering quality, resource lifetimes and frame generation need a supported NVIDIA device.
- **NGX inputs to verify**. Check upscaling jitter (`-Dsunflower.dlssFlipJitter=true` reverses the sign), frame-generation UV motion scale, matrix orientation, layouts and synchronization. Motion is RGBA16F for upscaling and native unwarped generation, RG16F after remapping for warp or upscaling.
- **Frame generation eligibility**. Upscaling and frame generation query NGX separately. Check the reported adapter and driver requirements for each feature. Successful upscaling does not establish that frame generation is available.
- **Linux driver discovery**. The packaged NGX wrapper looks for `libnvidia-ngx.so.1`. The development shell does not explicitly add `/run/opengl-driver/lib` to `LD_LIBRARY_PATH`. If initialization fails on NixOS, check whether the loader can find the driver there.
- **Diagnostics**. `Ngx` requests a log directory under `sunflower/ngx` and registers a callback for the game log. The available AMD runs cannot confirm the driver’s diagnostic output.
- **Windows packaging**. The Windows jar includes `nvsdk_ngx.dll`, `nvngx_dlss.dll` and `nvngx_dlssg.dll`. Loading these together on Windows remains unverified.
- **Device extensions**. The optional DLSS extension set is requested when creating the device, independently of the current selection.

## Frame Warp

- **Frame time trade-off**: The CPU waits for the GPU to finish tracing before reading the mouse. Only the turned picture can overlap with recording the overlays. An earlier 2560×1440 forest comparison records 51 instead of 55 fps (RX 9060 XT), and 43 with a margin of 8 %, which adds 17 % more pixels and 2.8 ms of GPU time. The margin of 4 % adds half as many: by a lake at that size, 27 fps without a margin, 26 with 4 % and 24 with 8 %, and with FSR 4 at half the size and frame generation 65, 63 and 60 traced frames a second. The warp itself takes 0.12 ms. These figures predate the [earlier picture submission](#distant-terrain-and-frame-times). Input-to-display latency is unmeasured.
- **Made-up edges**. If a turn exposes more than the overscan margin, the warp fills the missing strip using edge samples and any matching part of the previous picture. A wider margin traces more pixels. The amount of uncovered screen depends on the field of view, aspect ratio, actual turn and prediction error.
- **Turn prediction**. The predictor estimates upcoming movement from recent turns. Starting, stopping or reversing a turn can expose more of the edge than a steady turn.
- **Margin while inactive**. With a menu open or in third person, camera rays stop four traced pixels beyond the display. The targets keep their size to avoid reallocations. Denoising, upscaling and post-processing still cover the full images. The first turn after returning to first person cannot reuse skipped edges.
- **Only camera rotation is updated late**. Walking and clicking still use the earlier game state. Late input requires an active window, captured mouse and first-person player camera. Screens, overlays, sleeping and smooth camera disable it.
- **Detail in turns**. Warping resamples the exposed picture. The additional filter can soften fine detail, particularly near the reconstructed edges.

## Memory & Performance

The comparisons below are historical results from specific builds and workloads.
In particular, the Mosslorn GC profiles predate light grid pooling in `8d1c18a`.
See [current allocations and scaling](#dynamic-geometry-and-frame-costs) for the costs that still apply.

### Terrain and section builds

- **Greedy meshing in the measured scenes.** It takes triangles out of the BLASes of full-detail and distant terrain, but no vertices: both keep the four of every face. A layer with joined faces has a face map on the GPU, with a word per BLAS quad and another per face in a rectangle, and full-detail sections keep a copy of it on the CPU for as long as their mesh. At Faldokar's castle (12 chunks, traced at 1996×1124, Radeon RX 9060 XT) the terrain BLASes have 39 % fewer triangles and take 62.8 MiB less together with their material buffers and face maps, and in a pine valley there 35 % and 50.8 MiB. One pair of runs showed no gain in GPU frame time. In the worlds of the game test (a forest with a river, the Nether, the End and flat test worlds, counted over every mesh built in one run) joining leaves 43 % of the solid quads of full-detail sections and 35 % of those of distant terrain. Cutout faces, among them all leaves, and waving foliage keep every quad, as do slopes and faces without a full edge on the block grid, including short fence rails. The tops of slabs and paths are joined in their planes between those of the block grid, which the forest of the benchmark has too few of to show: its terrain BLASes have 3.35 million triangles with and without (12 chunks, 1920×1080, Radeon RX 9060 XT). In the slab floor test at 1280×720 on the same GPU, joining the four rows of half-height sides brings the 32 slabs from 52 triangles to 12. The face map grows by 16 bytes. The effect on frame time has not been isolated. Joining water and glass brings them to 3.24 million and saves 4 MiB there, and 1.2 of 24 MiB in the BLASes of distant terrain in the game test. The GPU frame time stays within what runs differ by: 14.6 to 15.2 ms over four runs, 15.1 ms before. Leaves are left out on purpose. Joining the cutout layer too brought the forest to 2.67 million triangles and saved another 18 MiB, but every pass that traces rays got slower and the frame took 15.6 ms in both of two runs. The translucent layer has not been measured over an ocean, where it should save the most. `DistantGreedyMesher` took 25 µs per BLAS on average over 57,821 builds in that run (Ryzen 5 9600X), on the render thread and before it joined rows of partial faces. It hasn't been timed with rows or on the mesh worker. The sections that a tile splits into at the handoff are meshed on the render thread and built in one frame, outside the budget of four tiles. The scratch space of the two meshers, the mesh worker's and the render thread's, grows to the largest distant mesh each has made and stays until the world closes. Build indices and upload pages grow with the sections built in a frame. The peak memory use of distant terrain while travelling fast has not been measured.
- **Greedy meshing scratch space** (`5cc74a3`). Through the morning forest screenshot at 12 chunks, 1280×720 on a Radeon RX 9060 XT, the pooled and per-section meshers made identical decisions and packed words for 17,510 layer builds. In that run the pooled mesher allocated 33.3 MiB of grid, quad and cell arrays against 711.5 MiB for fresh meshers. This counts cumulative array payloads, excluding row maps and finished meshes. Each borrowed pack retains scratch space between builds. Peak memory and frame time have no comparison here.
- **Section compilation** (`05745bf`). Through the first 365 ticks at the morning forest viewpoint, 12 chunks, 1280×720 on a Radeon RX 9060 XT, 41.5 million of 45.6 million model and fluid calls produced no quads. They skip material and foliage classification. The recorded ranges covered all 7.96 million quads in the completed meshes, counting rebuilds. These are counts from an instrumented run, without a timing or memory comparison.
- **Worker material IDs** (`8c684fe`). By the morning forest screenshot at 12 chunks, 1280×720 on a Radeon RX 9060 XT, the worker supplied 11,825 uniform ranges out of 25,375. Checking the shared IDs and mixed uploads against the previous representation covered 7.63 million quads. Layers with no ID array at upload account for 6.0 MiB of previous array capacity, cumulative across builds, excluding array headers. This measures neither peak heap use nor frame time.
- **Single-material layers**. In the morning benchmark forest at 12 chunks, 1280×720 on a Radeon RX 9060 XT, 4,260 of 9,547 full-detail layers use the material in their geometry record. This omits 805 KiB of IDs and 1,480 buffer allocations, counted on the same meshes. Face maps remain. Frame time has not been isolated.
- **Shared work with Minecraft** (`f23d229` to `976e97e`). In the 12-chunk morning forest at 1920×1080 on a Radeon RX 9060 XT (RADV, Ryzen 5 9600X), one short comparison measures 15.2 ms then 14.6 ms per GPU frame. Minecraft reports 58 then 63 fps at the end of the sample. The camera stands still in spectator mode with the benchmark defaults. After 400 ticks of warmup, the first report of the 160-tick sample is discarded, leaving two and three complete 120-frame reports respectively. The FPS reading is a snapshot. This short run cannot isolate individual changes or predict performance during movement. See the [rendering audit](vanilla-rendering-audit.md) for the original workload.
- **Second rendering pass** (`f7dc2f1` to `08d3c00`). In the same stationary 12-chunk morning forest at 1920×1080 on a Radeon RX 9060 XT (RADV, Ryzen 5 9600X), the earlier sample averages 14.61 ms per GPU frame and the second pass averages 14.95 ms. The final FPS snapshots are 63 and 59. Each sample has three complete 120-frame reports after the same warmup and first-report exclusion. The dry G-buffer pass measures 1.32 ms then 1.50 ms and the wait for late latch 0.40 ms then 0.56 ms. The sample is slower. These two runs do not establish the cause. The spectator view does not exercise hands or sustained chunk loading.
- **Terrain heaps** (`8103cc5`). In the morning forest at 12 chunks, 1280×720 on a Radeon RX 9060 XT, the vertex and index buffers backing installed mesh slices reserve 388 MiB with the smaller growth steps and 544 MiB with vanilla's. These are buffer capacities. The allocator searches more heaps and vanilla can defer other layers for a frame when a vertex heap grows. Loading time at large distances and oversized modded meshes have not been tested.
- **Terrain uploads** (`999f9f2`). In the 12-chunk morning forest at 1280×720 on a Radeon RX 9060 XT, the load and first 365 ticks sent 842 MiB directly to mapped pages. The dispatcher recorded 29,805 regions in 5,727 copy commands across 847 batches. Each batch has a barrier before and after it. The usual pool holds up to three 32 MiB pages. Extra uploads in a submission and large individual layers can need temporary pages. Peak usage and frame time under sustained flight have not been measured.
- **Terrain build indices**. In the morning benchmark forest at 12 chunks, 1280×720 on a Radeon RX 9060 XT, the shared index buffer takes 192 KiB instead of 384 KiB. One build of each joined layer in the snapshot takes 9.8 MiB of temporary indices, down from 19.6 MiB for those same layers at 32 bits. These are cumulative bytes, not peak memory. Larger layers also keep a separate shared 32-bit buffer when needed. Build time has not been isolated.

### Lighting and frame targets

- **Lighting and post-processing**. At `2167d11` against `7389ad8` in the stationary 12-chunk forest at 1920×1080 (1996×1124 traced, Radeon RX 9060 XT, RADV), the median of the GPU reports over 12 s goes from 13.96 to 13.84 ms in the morning with REBLUR and from 15.79 to 15.72 ms in rain at night with a torch and RELAX. Each report covers 120 frames and the first mixed report is left out. Cache resolve takes 0.12 and 0.11 ms against 0.16 and 0.15 ms. Bloom takes about 0.07 ms against 0.14 ms in both. Overlapping passes can move time from one timestamp to another. The frame differences are small for one comparison. Process CPU time goes from 5.58 to 5.46 s and from 2.47 to 2.86 s. The runs show no consistent CPU saving.
- **Light grid and frame targets**. At `8d1c18a` against `2167d11`, one 12.8 s pass per setting in the morning forest at 12 chunks, 1920×1080 on a Radeon RX 9060 XT and Ryzen 5 9600X, VSync off. With the default warp margin (1996×1124 traced) and 32 lantern edits, the median worker allocation per grid build falls from 1,227 to 105 KiB and build time from 0.42 to 0.39 ms. The two samples contain 210 and 221 builds with medians of 537 and 533 emitters. Render-thread allocation rises from 25.5 to 26.6 MiB/s. Process CPU time is 6.46 and 6.34 s. Frame targets use 547 and 500 MiB and tracked device-only allocations use 1,110 and 1,057 MiB. Median GPU time across complete reports after the first is 14.70 and 14.64 ms.
- **Fewer effects in the same forest**. At 1920×1080 on the same Radeon RX 9060 XT, with no lantern edits and frame warp, FXAA, soft sun shadows, bloom, volumetric light, colored light fog, diffuse GI, specular reflections and emissive lights off, frame targets fall from 374 to 268 MiB and tracked device-only allocations from 571 to 460 MiB. Median GPU time is 4.95 and 4.96 ms, process CPU time 3.85 and 4.07 s, render-thread allocation 21.9 and 23.1 MiB/s. These short runs establish memory savings. They do not measure GC pauses, resident heap at 256 chunks or a consistent frame time improvement.
- **Hand images at startup**. In the lighting and post-processing comparison at `2167d11` the targets take 547.4 MiB against 532.4 MiB. The allocation log accounts for the difference with the hand picture, pyramid and glow, which only one run allocates before spectator mode. The buffer for light at the camera takes 2,736 bytes against 304 bytes. There is no measured memory saving.
- **Lighting trials**. In the morning and wet forest views of the lighting and post-processing comparison a build with a shared volumetric tile, earlier camera clouds, material lookup changes and foliage packed in albedo takes 14.24 and 16.20 ms. With only the packing and rain changes left of those trials it takes 14.16 and 16.18 ms. The G-buffer keeps foliage in the motion image and the composite pass reads the half-resolution images directly. The individual costs of the discarded changes have not been isolated.
- **Sharp sun shadows**. At 1920×1080 on a Radeon RX 9060 XT in the morning forest at 12 chunks, the sharp shadow pass measures 0.65 ms with the first accepted blocker, down from 0.86 ms. The same short comparison includes the terrain and lighting changes. It does not isolate a frame-time gain from ending the ray early.
- **Single water hits**. In the night pool with a lantern above the benchmark forest, 1920×1080 on a Radeon RX 9060 XT, the GPU frame measures 18.1 ms against 19.2 ms in the short comparison of terrain and lighting changes. The sparse lighting pass and translucency together measure 3.70 ms against 3.68 ms. Passes overlap differently with the changed order, so no separate time saving is established for the skipped layer searches.
- **Cells with one light cluster**. In a snapshot of the morning forest at 12 chunks, 1920×1080 on a Radeon RX 9060 XT, 1,490 cells have one cluster and 970 of those have one emitter. Leaving out their alias tables saves 17.5 KiB in the same grid. The time of the lookup has not been isolated.

### Distant terrain and frame times

- **Distant face storage**. A trial keeping opposite corners for solid and translucent faces takes 39.6 MiB for visible mesh buffers against 66.0 MiB for all four corners, including IDs and face maps in both counts. In the noon forest at four full-detail chunks and distant radius 256, 1920×1080 on a Radeon RX 9060 XT, the GPU frame takes 8.93 ms against 8.70 ms. In the morning forest at 12 chunks with distant terrain off, the same shader change measures 13.97 ms against 13.56 ms. These are short samples with different render target allocations and slightly different geometry (585,160 and 586,244 distant faces). The extra work in shared shaders and the risk to full-detail rendering keep this format out.
- **Distant tile updates**. In the seeded forest at noon with four full-detail chunks and distant radius 256, 1920×1080 on a Radeon RX 9060 XT and Ryzen 5 9600X, the median CPU time of `DistantTiles.update` over the last 120 frames falls from 137 µs to 2 µs (256 and 257 visible meshes). This measures a settled camera. A move across a tile boundary or a change to which tiles hold faces still requires scanning the ordered tiles.
- **Distant tile lookups** (`f50b06d`). In a copy of the Mosslorn city at noon, 12 full-detail chunks and distant radius 256, 2560×1440 with FSR 4 Performance and frame warp on a Radeon RX 9060 XT and Ryzen 5 9600X, the scan of coverage after each change to the section BLASes took 56 of 566 render-thread samples while sprint-flying for 10 s through a street and 38 of 551 with mixed tile hashes, and 63 of 515 against 21 of 500 over the rooftops. The render thread took 10.85 then 10.30 ms of CPU per frame in the street and 6.38 then 6.35 ms over the rooftops, one run each, with different chunks loading. In that run, scanning all 9,000 BLASes after each rebuild and compaction took about an eighth of the 2 ms per frame while standing.
- **Distant meshes on a worker** (`9365dee`). In the same flights, meshing tiles took 56 and 55 % of the render thread's samples while it ran there. With the contents of the meshes made on their own worker, the update of distant terrain takes 18 and 22 %, mostly picking the visible meshes, uploading and the sections split at the handoff. The render thread takes 7.41 instead of 10.30 ms of CPU per frame in the street, with 25.5 instead of 29.3 ms per frame, and 4.74 instead of 6.35 ms over the rooftops, with 17.3 instead of 19.6 ms per frame, one run each. The worker was busy for about an eighth of each flight. Standing, the render thread takes 2.08 against 2.00 ms in the street and 1.19 against 0.91 ms over the rooftops, with no meshing among its samples. That run includes splitting tiles on the render thread as full detail reaches them.
- **Distant terrain handoff** (`043d738`). The comparison with `9365dee` uses one 15 s sprint flight per build through the Mosslorn street and another over the rooftops at noon. Both use 12 full-detail chunks and distant radius 256, 2560×1440 with FSR 4 Performance and frame warp, VSync and frame generation off, on a Radeon RX 9060 XT and Ryzen 5 9600X. The render thread spends 5.71 instead of 7.12 ms of CPU per frame in the street and 2.63 instead of 3.11 ms over the rooftops. Applying full-detail coverage to distant tiles takes 4 and 1 µs per frame against 701 and 223 µs. Neither flight splits a tile on the render thread, against 29 and 24 frames with splits. Distant BLAS builds peak at 48 per frame against 524 and 436. The street takes 21.70 instead of 24.31 ms per frame, with 30 instead of 54 frames above 33.3 ms. The rooftops take 10.66 instead of 11.46 ms, with 3 instead of 6 such frames. The slowest frame in each flight overlaps a garbage collection pause of over 30 ms. Standing for 7 s before each flight, distant instances in the TLAS rise from 1,252 to 3,356 and from 1,690 to 3,649. Frame time rises from 16.04 to 16.73 ms and from 9.55 to 9.75 ms. The flights include chunk loading, whose timing varies between runs.
- **Distant terrain allocations and TLAS preparation** (`35344e9`). Against `043d738`, one 15 s sprint flight per build through the Mosslorn street and one over the rooftops at noon on a Radeon RX 9060 XT and Ryzen 5 9600X, 2560×1440 with FSR 4 Performance and frame warp, VSync and frame generation off, 12 full-detail chunks and distant radius 256. Java Flight Recorder's thread counters over 14 s of each flight put the two distant workers together at 124 instead of 456 MiB/s in the street and 62 instead of 376 MiB/s over the rooftops. Large buffers remain expensive. With more whole tiles and power-of-two buffers, mesh allocations of at least 512 KiB outside thread-local allocation buffers total 1,228 against 581 MiB across the flights. G1 pauses total 257 against 466 ms, with 5 against 12 pauses over 20 ms. The longest pauses rise from 28.5 to 39.8 ms and from 35.5 to 43.1 ms. Both are mixed collections and overlap the slowest frames, 72.2 against 54.6 ms and 48.9 against 46.7 ms.
- **Frame times in the same flights**. TLAS preparation on the render thread averages 0.77 against 0.82 ms in the street and 0.36 against 0.56 ms over the rooftops. The GPU build takes 0.20 against 0.22 ms and 0.19 against 0.20 ms. Neither flight forces a split on the render thread. The street averages 45.8 against 46.7 FPS, the rooftops 96.2 against 94.0 FPS. Standing for 7 s before each flight gives 61.9 against 62.6 FPS and 82.9 against 104.2 FPS. In the stationary rooftop view the GPU gap at frame warp's late latch grows from 0.16 to 2.66 ms per frame with no GC pauses in either run. The reason for the longer gap is unverified.
- **Distant mesh pages and earlier frame warp submission**. At `1babdee` against `35344e9`, one 15 s sprint flight per build through the Mosslorn street and one over the rooftops at noon on a Radeon RX 9060 XT and Ryzen 5 9600X, 2560×1440 with FSR 4 Performance, frame warp with a 4 % margin, VSync and frame generation off, 12 full-detail chunks and distant radius 256. The mesh worker allocates 28 instead of 81 MiB/s in the street and 20 instead of 45 MiB/s over the rooftops over 14 s of each flight. Java Flight Recorder counts no byte arrays of at least 512 KiB from `DistantMeshBuffers` outside thread-local allocation buffers, against 367 totaling 1,259 MiB. Across both flights at that revision the largest sources in that size range are vanilla's sky and block light storage copies (760 MiB) and `LightGridBuilder` (318 MiB). G1 pauses total 263 against 310 ms, with 7 against 6 longer than 20 ms. The slowest frames still overlap collections.
- **Late latch in those flights**. The GPU gap between tracing and display mapping averages 0.24 instead of 0.66 ms in the street and 0.19 instead of 0.36 ms over the rooftops. The extra queue submission takes 30 and 23 µs of CPU time per frame. The gap excludes any wait for vanilla's overlays after display mapping. The flights average 50.3 against 49.3 FPS and 100.2 against 97.8 FPS. The 99th percentile frame times are 36.8 against 35.4 ms and 21.8 against 23.8 ms. The worst frames take 48.2 against 53.5 ms and 43.2 against 49.5 ms. Standing for 7 s before each flight gives 60.7 against 62.1 FPS and 104.7 against 100.8 FPS. The 2.66 ms stationary rooftop gap doesn't recur even on the earlier build. Chunk loading varies between runs and the two changes haven't been timed separately.

### Other scene measurements

- **Finer radiance cells and short bounces**. One morning pass per build against `818dc04` on a Radeon RX 9060 XT at 1920×1080 with TAA, 12 chunks and a 4 % frame warp margin gives median GPU times of 15.16 to 14.97 ms over the forest, 17.43 to 17.59 ms over the river and 13.28 to 13.42 ms facing the opposite bank. The river's translucency pass takes 2.99 and 3.18 ms. On the bank, diffuse GI takes 2.87 and 2.94 ms and the cache update takes 0.68 and 0.72 ms. Each view has one to three complete 120-frame reports after the first is dropped. This is too short to establish a consistent change in frame time. Over the forest, occupancy rises from 30.1 % to 33.1 % of slots and the share of full buckets from 0.34 % to 0.56 %. The cache buffers still take 30 MiB.
- **Inactive frame warp and reflected layers**. One short comparison against `85b01ac` on a Radeon RX 9060 XT at 1920×1080 with TAA and 12 chunks includes both changes. Over the forest in third person, median GPU time goes from 14.41 to 14.16 ms at the default 4 % margin and from 17.98 to 15.30 ms at 20 %. Over the river with frame warp active at 4 %, it goes from 16.92 to 17.42 ms. The river's translucency pass takes 2.52 and 2.94 ms, specular GI 0.34 and 0.43 ms. Each figure uses one or two complete 120-frame reports after dropping the first report of each view. The small differences need longer runs to distinguish them from run-to-run variation. The targets keep their size.
- **Storm without colored fog**. In the Nether wastes at 1920×1080 on a Radeon RX 9060 XT, the render targets take 328.1 MiB instead of 400.4 MiB. The three grid passes are absent. The storm pass takes 0.13 ms in both runs.
- **Short terrain and lighting comparison**. The comparison recorded at `f23d229` uses one pass before and after the terrain, light grid, shadow, water and storm changes at 1920×1080 on a Radeon RX 9060 XT, with TAA and without frame warp. Median GPU times of the complete profiler reports after skipping the first one in each scene are 14.1 to 13.6 ms in the morning forest at 12 chunks, 13.3 to 12.6 ms with sharp shadows, 19.2 to 18.1 ms above its night pool, 8.9 to 8.7 ms at noon with four chunks and distant radius 256, and 11.5 to 10.7 ms in the Nether wastes without colored fog. One to five reports per scene and small differences in loaded geometry limit the precision. The passes overlap, so their times do not isolate the cost of each change.
- **Particle transforms** (`08d3c00`). The hands checks with a campfire at 1280×720 on a Radeon RX 9060 XT skipped 2,949 model-view copies and transform requests for empty particle groups. Minecraft can reuse its last transform, so this count does not measure GPU uploads. The time saved is unmeasured.
- **Particle motion** (`f2169ac`). The hands checks with a campfire at 1280×720 on a Radeon RX 9060 XT recorded 88,920 particle vertices with history and 1,032 needing the camera offset. The first group skips a redundant write of the previous position. No custom layer with unmatched identities occurred. This counts writes without measuring time.
- **Hand projection** (`ad41278`). Through the 12-chunk forest and hands checks at 1280×720 on a Radeon RX 9060 XT, 869 hidden-hand frames skipped setup. All 1,190 visible-hand matrices matched a fresh projection. Setup changed the cached matrix version once. This counts work without measuring frame time.
- **Hand bounds** (`bb60eb8`). In the 1280×720 hands checks on a Radeon RX 9060 XT, the rectangle and gap matched the triangle scan in all 1,269 captures. The check covered the shield, enchanted sword, glass, map and torch by day and night. It projected 124,784 corners before triangulation and 187,176 after. This is a correctness check. Frame time and memory savings are unmeasured.
- **Texture descriptors** (`f21d827`). At 1280×720 on a Radeon RX 9060 XT the filtering, portals and entities, and hands scenes need 86 texture array writes over 5,604 traced frames, including a resource reload. The time saved has not been isolated.

### Dynamic geometry and frame costs

- **Dynamic geometry**. The renderer captures and uploads dynamic triangles and rebuilds their BLASes each frame. A triangulated quad contributes six vertices. `TextureTable` caps the table at the smaller of 512 and the device limit. The block atlas and white texture reserve two slots, leaving at most 510 others. Excess textures use white.
- **Screen-sized memory**. The picture motion target takes eight bytes per traced pixel. TAA adds two RGBA16F images. The exposed picture is RGBA16F, but the shared scratch image drops to 1×1 without FXAA, a hand area or HDR. Frame warp keeps a previous exposed picture and display-sized color and depth. Native unwarped frame generation skips the extra depth and motion pair. `FrameTargets` releases full-sized optional images when their effects are inactive. F7 defers destruction of frame images and denoiser pools. Pipelines, constant buffers and the radiance cache can remain resident.
- **Radiance cache memory**. `RadianceCache` reserves 65,536 buckets of eight slots. Each slot takes 24 bytes for the entry and 36 for samples, totaling 30 MiB before allocator overhead. The optional occupancy readback adds 2 MiB. Full buckets can prevent insertion. Use `-Psunflower.profile` to check occupancy on the actual route.
- **Radiance cache sampling**. The update pass selects one pixel per block of `cachePathSpacing` on each axis. The spacing scales with traced resolution, but coverage, surface angles and existing samples determine how many rays actually run.
- **CPU cost of the TLAS** still scales with loaded terrain when the camera moves or the scene changes. Stable slots skip the terrain scan. Fixed geometry ranges reserve some unused 64-byte records per instance. Dynamic geometry and the GPU TLAS still rebuild each frame.
- **Light grid in lava lands**. The grid rebuilds asynchronously after emitter changes or when the camera drifts more than eight blocks along any axis from the build center. Completed builds still need a device-local upload. The [pooled builder comparison](#lighting-and-frame-targets) measures forest lantern edits, not large lava lakes.
- **Quality controls**. Players can save settings profiles, change resolution and toggle individual effects. There is no general ray-budget preset. Many sample counts are shader constants, and some passes vary their work with the scene.

### Earlier rendering comparisons

- **Geometry bandwidth and shader cost.** With 20 zombies and a held torch, indexed dynamic quads reduced uploads from about 420 to 276 KiB per frame. But with both indexed quads and packed terrain materials, the dry G-buffer took 3.03 ms in a native 1440p forest view on a Radeon RX 9060 XT. Restoring triangle lists and separate material buffers brought it back to 2.23 ms. These short tests did not cover large mob farms or isolate the air visibility pass.
- **Historical GPU cost with ReSTIR GI**: At 1920×1080 a frame over a forest took about 16–17 ms by day and at night (RX 9060 XT, with the frame warp's margin) while it still had ReSTIR GI, which took 1.4–2.0 ms of that, 3.9 ms of it for the denoisers and 0.2 ms each for TAA and for color grading with FXAA. The light in the air takes about 2.1 ms in a village at night at 2560×1440, where the rays per pixel that came before it took 4 ms. Before the denoisers came, the frame took 12.7 and 11.5 ms: 2.5 ms for the rays of diffuse indirect light and 1.4 ms for the spatial pass of ReSTIR GI (removed since), 0.6 ms for the radiance cache and 0.3 ms for reflections, 1.8 ms for translucent surfaces, 1.5 ms for the G-buffer, 1.2 ms for ReSTIR DI, 0.6 ms each for sun shadows and the volumetrics, 0.5 ms for the composite pass, 0.1 ms for the clouds (0.2 ms with half of the picture full of them, 0.3 ms in their midst), and 0.4 ms for the acceleration structures. The passes that trace rays vary by 20 % and more between runs and even within one, so only compare shaders that take turns within a run. Caves, the Nether, and the End haven't been measured at that size. These figures include passes and schedules that differ from the current renderer.
- **Water that fills the screen**. On a Radeon RX 9060 XT at 1920×1080 with TAA, looking down at a pool in Faldokar, the camera and translucency passes together took 6.3 ms with reuse of a single water hit and 7.5 ms without it. Looking across the pool at reflected pillars they took 3.9 ms and 4.7 ms. These are individual 120-frame reports from one short comparison during development, including the reflection changes. Reuse costs more in the camera pass. Scenes with several layers still need the search and have not been timed.
- **Light on water, glass and hands**. In the morning street beside a pool in Mosslorn, the GPU took 16.7 ms per frame with the projected cell area, separate rays on the two sides of translucent blocks and the hand rays updating the cache. It took 15.8 ms at `1babdee`. The pass that lights translucent blocks took 0.64 ms and the hands 1.67 ms, against 0.18 ms and 0.92 ms. This is one short comparison with validation on a Radeon RX 9060 XT (RADV) at 2560×1440, 12 chunks, FSR 4 Performance, 4 % frame warp margin (1331×749 traced), RELAX and no frame generation. The camera and world stood still. The cost depends on how much water and glass is in view and how many cells the rays find empty.
- **Earlier radiance cache comparison**: `gi_diffuse` gets 1 ms faster over the forest, and another 0.17 ms at 2764×1556 without the shadow ray for cells it didn't know, but finding the light takes 0.46 ms and averaging it 0.13 ms, more than the 0.1 ms it was meant to. The [lighting comparison](#lighting-and-frame-targets) measures a later cache resolve implementation.

## Edge Cases & Platform Limits

### Device loss

One automated Stonehill Castle capture at 2560×1440 on a Radeon RX 9060 XT (Linux, RADV, Vulkan validation enabled)
ends with `VK_ERROR_DEVICE_LOST` while Minecraft waits for a semaphore. The kernel reports a graphics ring timeout
for the Java render thread and a successful ring reset. The client crashes while preparing the eleventh view.
The log contains no preceding VUID or synchronization hazard. The cause and frequency are unknown.
An earlier log entry concerns an unknown Axiom game rule in the save. No evidence connects it to the reset.

### Debug views and shader reload

- **Wireframe** shows the nearest visible triangle, including the clear parts of glass and water. Hidden geometry and the internal bounding boxes of acceleration structures are outside this view. Lines fade on triangles too small to separate their edges.
- **`F10` keeps layouts**: A reloaded shader has to have the bindings and push constants of the one it replaces. Any other change needs a restart.

### Window and pipeline lifetime

- **Live window resize**. The game-test launcher starts at its target size to avoid an oversized first frame on growth. A prior report attributes a swapchain validation error to vanilla. There is no current paired resize trace with and without Sunflower, so attribution and reproducibility remain open.
- **First-use pipelines**. Wireframe, generation input remapping and the standalone presentation passes can compile when first used. The native unwarped frame-generation path skips input remapping. The first-use stall has no isolated timing.
- **Startup pipeline errors**. By design (`ced74fe`), `ShaderPreparation` waits for the worker tasks without propagating their errors. A failed Vulkan pipeline compilation can surface only when `ShaderPipelines.Pipeline.handle` first needs its result. Missing shader files fail earlier, during registration.

### Device support

- **Device reports**. Library and device checks can succeed before a context is created. Only rendering exercises dispatch and presentation. `Choices` caches failures for the life of that selector. The packaged DLSS SDK version can differ from the driver implementation.
- **Hardware requirements**. Sunflower requires Vulkan 1.4 and the [ray tracing feature set](../src/client/java/com/synsenetwork/sunflower/client/vulkan/RayTracingFeatures.java), including host image copy, ray queries, acceleration structures, buffer device addresses and descriptor indexing. Driver version alone does not establish support.

### Motion and reprojection

- **Motion vector gaps**. One picture vector follows the layer with the greatest visible share. Faint layers, animated textures and scenery behind moving water can have different motion. Upscaling and frame generation still use opaque depth. The remapping pass changes coordinates, not layer ownership. Unmatched particle history falls back to camera motion.
- **Reprojection view**. The debug view samples the previous color with a linear sampler. Its difference image can highlight texture edges even with correct motion. A broad region of high error warrants investigation.

### Validation and test coverage

- **Coverage gaps**. No recorded test establishes survival portal travel, compatibility across modded dimensions and biomes, or fast movement with view bobbing. The portal rendering checks alone do not verify travel.
- **Reading validation output**: The layer reports "WRITE_AFTER_READ hazard detected" and the like, without `SYNC-HAZARD` and often without `VUID`. Look for `/ERROR]` lines in the log instead.
- **Synchronization validation coverage**. A clean log alone cannot establish that the buffer addresses read in `terrain.slang` remain valid. Review the lifetime of the mesh slices and their backing buffers through the last GPU submission that uses them.
- **CI workflow**: [The GitHub Actions build](../.github/workflows/build.yml) runs `./gradlew build` in the Nix development shell on Linux. It does not launch Minecraft or exercise Vulkan validation.
