# Sunflower — Agent & Contributor Guide

Sunflower is a Java 25, Vulkan 1.4 + Slang hardware ray-tracing mod for Minecraft 26.3 (Fabric).

## Architecture

- **Standalone on vanilla Vulkan (`RenderPearl`)**: Hooks directly into Minecraft 26.3's native Vulkan backend (`VK_KHR_ray_query` + `VK_KHR_acceleration_structure`).
- **Primary ray tracing**: Bypasses vanilla world draws, traces primary rays into the TLAS, and copies color and reverse-Z depth back to vanilla's main target so vanilla overlays, block outline, and HUD draw on top.
- **A frame in five parts**, each with a class that has the order of its steps: `Scene` (what rays meet), `EnvironmentPasses` (sky, caustics, wakes), `LightPasses` (linear light), `PicturePasses` (an exposed picture) and `FrameOutput` (frame warp, hands, HDR, generated frames). `SunflowerRenderer` only calls them in turn.
- **Two packages that all others stand on**: `client/gpu` is our own layer over Vulkan, and `client/data` has the Java side of everything that a shader reads.
- **Slang shaders**: Shaders live in folders by topic under `src/client/shaders/`, entry points end in `_pass.slang`, and they compile to SPIR-V 1.5 with `slangc` via Gradle. ReSTIR DI and PT are those of NVIDIA's RTXDI, whose headers `nix/rtx-shaders.nix` fetches.
- **HDR output** (`client/render/hdr`, off by default): HDR10 or scRGB on vanilla's swapchain. Vanilla's 8-bit main target gets a backdrop of the picture, and its blit to the swapchain gets what `HdrOutput` puts together from both.
- **Denoising**: NVIDIA NRD's RELAX for diffuse light and reflections and SIGMA for soft sun shadows, called from Java through FFM (`client/nrd`, no C++ of ours). `shell.nix` builds the library from `nix/nrd.nix`. TAA smooths edges. Upscaling and frame generation each use a common interface across vendors (`Upscaling` in `client/render/upscale`, `FrameGeneration` in `client/render/framegen`, off by default): FSR 4 and FSR 3.1 (`client/fsr`, `nix/linux/fsr4up.nix`, `nix/linux/fsr4fg.nix`, `nix/linux/fsr3.nix`), and DLSS (`client/dlss`, `nix/linux/ngx.nix`, `nix/windows/ngx.nix`). `nix/natives.nix` makes one folder of all vendors' libraries per system, which the dev shell uses and `linuxJar` and `windowsJar` pack into the mod (`client/natives`); the Windows jar has only run in Wine.

## Documentation

Keep these files current whenever features, architecture, or known gaps change:

- `docs/features.md` — what is implemented today.
- `docs/architecture.md` — what the code can't tell on its own: how a frame goes through all classes, what two places have to agree on, and why things are as they are, with what was tried and dropped.
- `docs/limitations.md` — current visual, memory, performance, and testing gaps.

How to write them:

- **Put text where its topic already is**: A feature's section goes next to its neighbours in the order of the frame, never at the top or the end of the file because it is the newest.
- **What a class or a pass does stands in its Javadoc or the comment at the head of the shader**, and not a second time in `docs/architecture.md`. That one gets a line when a feature comes with a reason, a contract between two places or an attempt that failed, and none when it has nothing of the kind.
- **Write an entry like the ones around it**: a bold name and a few sentences, not a paragraph that starts mid-sentence.
- **Say what is, in the present tense**: No "now", "new" or "was changed"; the history is in `git log`. Plain sentences in the words the code uses.
- **Only numbers that were measured**, with the GPU, the resolution and the scene. For anything else write that it hasn't been timed or hasn't run (Windows has only run in Wine, and there is no recorded check of scRGB). Older numbers are those of a Radeon RX 9060 XT, newer ones of a GeForce RTX 5080, both on Linux. The numbers of an optimization go into `docs/limitations.md` with its commit, also when they say that it saves memory and no time.

## How to Work

- **Read the neighbours first**: Before adding a class, a pass or a shader, read the nearest existing one and build the new one the same way: the same words (`picture`, `traced`, `shown`, `backdrop`, `finished frame`), the same lifecycle (`beginFrame`, `record`, `release`, `close`), the same kind of Javadoc, and the machinery it already uses (`BlasBatch`, `BlasCompactor`, `Barriers`, `TlasBuilder`'s caching). The code is valued for being consistent, more than for any single rule below.
- **Add to what is there, in its shape**: The diff of a feature shows the feature. Put the new steps into the existing method and keep its loops, names and comments, rather than rebuilding the method around them. When a class gets a new duty, add a sentence to its Javadoc: don't replace the one that says why with one that says what.
- **One feature at a time, one commit each**: Commit cohesive, buildable units with clear messages: a subject that says what the commit does, and a body of plain sentences on what the code does and why. Do not commit unless explicitly asked (or pre-approved for a long-running, large-scope unattended job), and never push unless explicitly asked. So when a feature is finished and verified, say so and ask whether to commit it before starting the next. Several features in one uncommitted tree share files and have to be pulled apart by hand afterwards.
- **Find the cause before working around it**: When something fails next to your change, reproduce it without the change before blaming the change. An FSR 4 validation error was once put down to HDR and "fixed" by forcing FSR 3.1, though it had been there in SDR all along.
- **No silent fallbacks**: What can't run stays off and says why where the player reads it (`whyNot`, `DeviceReport`, the settings screen). Never swap in another vendor, mode or format quietly. Those texts are for players: they never name a Gradle task or a file of this repository.
- **Design for the largest setting, not the default**: When a slider's maximum grows, count every loop per frame, allocation and GPU object again at that maximum (distant terrain at 256 chunks is about 12,900 tiles, each with up to two BLASes), and write in `docs/limitations.md` what grows with it and what hasn't been measured.
- **Check that a new dependency can reach players**: Before building on another mod or library, find its licence and how it would ship in `linuxJar` and `windowsJar`, and ask the user if it can't. What only runs from a jar rebuilt locally says so in `docs/limitations.md`.
- **Leave nothing behind**: Remove the first attempt when a second replaces it, and with it its files, fields, parameters, imports, system properties and environment variables. Take temporary measuring code out again. Nothing is kept "for later".
- **A cleaner design is reason enough**: "No faster" does not decline a change that makes the code or the structure simpler. Decline for a real cost: slower, riskier, a changed look, untestable, or worse code.
- **The user plays the game from this working tree**, often while you work, and a GPU hang in any run resets their desktop. Keep the tree runnable at every moment, keep a new GPU path off by default until it has passed a validated run, and check `pgrep -af java` before starting a game: if one is running, ask, never kill it.
- **Review your own diff before you call it done**: Read every changed file as a reviewer would, rule by rule against this file, and fix what you find. Most of what a review of agent work turns up is a rule written here.
- **Measure the final code, not the prototype**: Say whether an optimization saves time, memory or both, from a run of the code that will be committed. Greedy meshing made the camera pass 15 % faster as a prototype and no faster as built, and was still worth its 60 MiB. Count what is left before proposing the next step (which layers the remaining triangles are in), with temporary code that is removed again.
- **Report what was run**: Which scenes, with which settings, and what was not run. Look at a screenshot before saying how something looks, and say whether a shown image is a debug view.

## Build, Run & Validation Commands

The project requires **JDK 25** and **`slangc`**, both provided by `shell.nix`. Always run Gradle inside `nix-shell`:

```bash
nix-shell --run "./gradlew build"
nix-shell --run "./gradlew compileShaders"
nix-shell --run "./gradlew runClient -Psunflower.validation -Psunflower.mute"
nix-shell --run "./scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation"
nix-shell --run "./gradlew linuxJar windowsJar"   # the mod with its libraries for one system each
nix-shell --run "./gradlew runLinuxJar"           # that jar in build/run/jar, as a player would have it
```

### Runtime & Testing Rules

- **Always mute audio during automated runs**: Use `-Psunflower.mute` or `ALSOFT_DRIVERS=null` (`runClientGameTest` sets it automatically).
- **Never run two Minecraft clients concurrently** from this workspace (they contend on `build/generated/shaders` and lock files).
- **Never modify user saves** under `run/saves/`. Use `runClientGameTest` (which runs in `build/run/`) or a disposable copy.
- **Validate every GPU change** with `-Psunflower.validation` (core + synchronization validation). Require 0 VUIDs, 0 sync hazards, 0 device losses, and clean exit.
- **Read a validated run by its error lines**: Count `/ERROR]` in the log, not `VUID`: synchronization hazards read `WRITE_AFTER_READ hazard detected` and name no VUID. The one line that every game test has is vanilla's `Illegal option value 0 for Anisotropic Filtering`. On NVIDIA, DLSS has `WRITE_AFTER_WRITE` hazards on images of its own (`nv.ngx.dlssd.resource`, `nv.ngx.dlssg.resource`), and `diagnostics` breaks the config file on purpose, which takes two lines.
- **A "5s timeout reached when waiting for VK semaphore" under validation is rarely a GPU hang**: The layer skips a submission that it reports a hazard for, and its semaphores are never signaled. Fix the first error a few seconds earlier in the log.
- **Cap test & benchmark runs**: Use `-Psunflower.scenes=<list>` to run only the affected scene group(s), and never the full suite unless asked. Keep benchmarks to a single short before/after pass (at most ~5 minutes total, never multi-pair 20+ minute sweeps unless explicitly requested), and stop early rather than letting a run drag on.
- **Benchmark on real 3D worlds**, never superflat.

### Game Tests

- **A feature gets a scene group of its own** (`HdrScenes extends SceneGroup`, an entry in `Scene` of `SunflowerGameTest`) rather than more steps in another feature's group, so that `-Psunflower.scenes=` can run it alone.
- **Check state, not only pictures**: Throw an `AssertionError` where the game can tell that something is wrong (the output that is in use, the generator that ran, presents per second), and take screenshots for what only eyes can judge. A comment says what each step is there to prove, and a method is named for that (`joinedWall`), not for the debug view it looks through (`wireframe`).
- **Never wait for a number of ticks**: `screenshot`, `picture`, and `stats` wait by themselves until the terrain is complete and the light has settled. Call `visit` before commands that change a place that isn't loaded yet, and `screenshotNow` for what changes while it is looked at. Wait for a condition otherwise, and for a named time only where time itself is what is tested.
- **One source for each test switch**: A Gradle property that `build.gradle` hands on as `-Dsunflower.*`, or the variable that the harness sets anyway (`RT_HDR`). Not a second variable for the same fact.

## Clean Java Code Rules

Write Java that reads cleanly top-to-bottom without unnecessary ceremony:

- **Prefer early returns and guard clauses over nesting**: Return or `continue` early for empty/inactive/invalid cases so the main path stays at low indentation.
- **Separate logical clumps with blank lines**: Inside methods, group related statements into short, cohesive blocks separated by a single blank line (e.g. validation/setup, core work, recording/cleanup). Avoid both unbroken walls of code and blank lines between every line.
- **Avoid micro-functions — inline trivial logic**: Splitting along real, substantial phase boundaries (`prepare`, `record`, `write`) is fine, but do not fragment code into tiny (<3 line) single-use helpers that force jumping around to read linear flow. Keep trivial steps inline.
- **Split long methods at their phases**: A loop that takes results, builds, schedules and picks in one body of 80 lines is four methods named for those phases (`collectReads`, `buildMeshes`, `startReads`, `pickVisible` in `DistantTiles`), called in order from a short one. A helper that needs eight parameters to carry the locals of the loop it was cut from is no phase: leave the loop and move out the step with few inputs (`buildStructure` in `DistantMeshBuilder`).
- **Lifecycle methods return nothing**: `beginFrame`, `update` and `record` do the work of their step. A value that the caller needs has a getter of its own (`DistantTerrain.renderDistanceBlocks()`), not the return value of `beginFrame`.
- **A budget counts what its name says**: `BLAS_PER_FRAME` limits builds, not the results taken before them, and its Javadoc names what is exempt and why.
- **One job per class, in the package of its topic**: `HdrDisplay` picks the swapchain's format and `HdrOutput` records the passes; they began as one class in `render/post`. What carries a result doesn't make it: `SectionMaterials` holds a section's `GreedyMesh`, and `SectionMaterialRecorder` runs the `GreedyMesher`. A feature gets a package of its own under `render/` (`hdr/`, `framegen/`, `upscale/`) instead of growing a neighbour's.
- **Extend what exists instead of adding a twin**: A second format or mode goes into the pass that is there, as a field of its settings (`OutputSettings.headroom`), not into a copy of the class or shader with a suffix. Two passes that read the same inputs and write the same image are one pass.
- **A named factory or an enum instead of a boolean parameter**: `ComputePipeline.onFirstUse(...)` and `ComputePipeline.standalone(...)`, not `new ComputePipeline(..., true, false)`. Likewise two methods for two steps (`reloadShaders`, `pollShaderReload`), not one with a mode.
- **Keep platform and vendor differences in one named place**: A feature set of its own (`RayTracingFeatures.FSR_4_ON_LINUX`) and one check (`FsrVersion.checkDevice`), not `Platform.get()` ternaries inside what all platforms share.
- **Keep the public surface small**: Don't open up a class's inner steps for one caller. If a caller has to finish something for a class (`gpu.pipelines.finishReload(true)` in the renderer's `close`), that belongs inside the class.
- **Use clean abstractions where they simplify the renderer**: This is a rendering engine, so clear abstractions (render passes, GPU resource wrappers, pipeline/scene interfaces, geometry sources) are encouraged whenever they keep ownership, Vulkan state, and extension points clean and readable.
- **Use clear, concrete names**: Name variables and constants for what they mean, including units where ambiguity hurts (`sizeBytes`, `quadCount`, `scratchAlignment`). Replace magic numbers with named `private static final` constants, and in Slang with `static const`: the colors, widths and thresholds of a pass too (`JOINED_COLOR`, `LINE_END` in `wireframe_pass.slang`).
- **One name for a feature, everywhere**: The config field, the setting's key and label, the package, the classes, the scene group and the docs use the same words (`distantTerrain`, `distant_terrain_radius`, `scene/distant`, `DistantTerrain`, `Scene.DISTANT_TERRAIN`). A vendor's name only goes on the classes that call its API (`VoxyWorld`, `VoxyMesher`). Never "LOD" in one place and "distant" in the next. The same goes for what a feature does: faces are "joined" in the code, the tests, the settings and the docs, not "merged" in half of them.
- **Only `client/gpu` knows Vulkan**: Everything else records through `GpuCommands` and `Barriers`, and says what it means with our own types (`PixelFormat`, `ImageUse`, `BufferUse`, `Binding`). If one of them lacks something, extend it there, in our words and not as a second name for a flag. Only the vendors' libraries (`nrd`, `fsr`, `dlss`), which want Vulkan's handles, the classes that show pictures on screen (`HdrDisplay`, `FramePresenter`, `FramePacer`) and the mixins of vanilla's backend use Vulkan too.
- **Don't alias library or Vulkan constants**: Those that do use `VK14.VK_*`, `KHR*.VK_*`, and other library constants directly (or via `import static`) instead of re-declaring them under shorter `private static final` names.
- **What a shader reads is a type in `client/data`**, with the name of the Slang struct. It is a record that implements `ShaderStruct` and writes itself, with no logic but that of its layout. The class that has the values fills it in, and the pass hands it on. `data` knows nothing of `scene` or `render`.
- **Name methods for what they do**: `recordCreation`, `encode`, `chooseFormat`, where `measured` and `encodePicture` stood before. No abbreviations beyond the ones of the trade (`tlas`, `blas`).
- **A limit or default lives once**: in the class that applies it (`HdrDisplay.MIN_PAPER_WHITE_NITS`), and the settings screen, the config comment and the shader take it from there or name it.
- **Comments explain *why*, not *what***: Keep Javadoc brief and focused on invariants (thread affinity, ownership, coordinate space, Vulkan layout). Do not write comments that restate the next line of code.
- **Every class says what it is**: A class Javadoc of a few lines on what it is for and what it owns. A field, parameter or return value whose meaning isn't in its name and type gets a line: the unit, the format, the coordinate space, what `null` or 0 means, who orders the barriers.
- **Say which thread**: Everything is the render thread's unless its Javadoc says "Any thread". What a worker touches is a snapshot (`List.copyOf`) or thread-safe (`LongAdder`), never a collection that the render thread changes meanwhile.
- **Numbers for people are rounded and carry a unit**: `41.7 ms`, not `41.701879`, formatted with `Locale.ROOT`. That goes for logs, F3 and reports.
- **Format as the files are**: 4 spaces, no tabs, at most 120 columns, in Java and Slang. Import a class instead of writing its qualified name inline (`java.util.Arrays.fill`).
- **Avoid global `static` state and static utility methods**:
  - Reserve `static` for constants (`private static final`), clear factory methods (`SunflowerBuffer.hostVisible(...)`), and the rare singleton entry point required by Minecraft/Fabric hooks (`SunflowerRenderer.instance()`).
  - Never mix static and instance APIs on the same class: if a class is instantiated (like `Gpu` or `SunflowerRenderer`), expose its behavior as instance methods on that object rather than static helpers or static facades.
  - Prefer giving state and operations an owning object (e.g. `FrameUniforms`, `Gpu`) over static utility classes.
- **Default to immutability and modern Java 25**:
  - Mark classes and fields `final` unless subclassing or mutation is required.
  - Use `record` for small value carriers (`Event`, `Build`, `SectionBlas`). A record holds values, never GPU resources or the work of making them: the faces of a tile are a `DistantSurface`, and `DistantMeshBuilder` turns them into buffers and BLASes.
  - State that comes and goes together is one object, there or `null` (`DistantTiles` for the world that is open), not several `@Nullable` fields that `clear()` resets one by one.
  - Never use `var`: write every local's type out, also where the line repeats it (`VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)`) and in for-each loops. What a method returns or a field holds isn't on the line, and diffs are read without an IDE.
  - Always scope `MemoryStack` and temporary native allocations with `try`-with-resources (`try (MemoryStack stack = MemoryStack.stackPush())`).
- **Keep resource lifecycles explicit**: Classes owning GPU handles implement `AutoCloseable`, release resources through `Gpu.queueForDestroy`, and guard against double-close or null handles.
- **Mixins stay thin**: One lies in the package of the class it changes, its methods are `sunflower$` and a verb, and its Javadoc says why vanilla's behaviour has to change there. It asks one of our objects and hands vanilla's values on (`renderer.output.hdr.drawsVignette()`); conditions and state live in our classes. Without a renderer, or with it inactive, vanilla does what it always did. Register it in `sunflower.client.mixins.json`.
- **Vendor libraries are called from Java through FFM**: No C or C++ of ours, also not as a shim. Offsets of their structs are constants named after the C fields, checked once against the real headers with a throwaway compile that isn't committed.

## Vulkan & Slang Safety Rules

- **Vulkan 1.4 is required**: `VulkanInstanceMixin` raises vanilla's instance to 1.4 and `VulkanBackendMixin` turns away older devices. Use core commands (`VK12`–`VK14`) and don't write fallbacks for older versions.
- **Enable features through their own structs**: List new ones in `RayTracingFeatures`. Never chain `VkPhysicalDeviceVulkan13Features` or `VkPhysicalDeviceVulkan14Features`, which repeat the features of structs that vanilla already chains (`VUID-VkDeviceCreateInfo-pNext-06532`).
- **Name barriers after the work they separate**: Add a method with exact synchronization2 stages and accesses to `Barriers`. Use `full` only where our commands meet vanilla's.
- **Push the descriptors of a pass**: Only set 0 (`SceneBindings`), whose texture array is too large to push, has a descriptor pool. Everything else goes through `PassDescriptors`.
- **Treat 64-bit GPU device addresses as unsigned**: Addresses on RADV can have bit 63 set. Align with bitmasks (`Gpu.alignScratch`), never signed division or `< 0` checks, and log with `Long.toUnsignedString`.
- **Static GPU data lives in device-local memory**: Vertices that are written once go through a staging buffer of that frame and a copy (`DistantMeshBuilder`, `Barriers.copyToBuild`). `SunflowerBuffer.hostVisible` is for what the CPU rewrites every frame (uniforms, TLAS instances, dynamic meshes). Every BLAS that stays more than a frame is built with `ALLOW_COMPACTION` and compacted through `BlasCompactor`.
- **Write TLAS instances in `TlasBuilder`, a method per kind of geometry**: Each writes nothing while the camera and its revision stand (`writeTerrain`, `writeDistant`), and a source of instances has a `revision()` that changes with its list or any of its BLASes.
- **What keeps sprites or atlas coordinates checks for a resource reload**: Vanilla makes a new `BlockStateModelSet` at each one and only marks its sections for recompiling: `SectionRenderDispatcher.dispose` isn't called, so `releaseScene` doesn't run (`DistantMaterials.isCurrent`).
- **Always pass explicit element counts**: Never derive draw, instance, or section counts from padded/aligned buffer byte sizes.
- **One shared `RayQuery` per Slang shader**: On RADV, each additional `RayQuery` variable significantly slows the entire shader. Reuse a single `inout RayQuery<RAY_FLAG_NONE>` across primary and secondary rays.
- **Keep mirrored CPU/GPU structs tightly documented**: Any buffer layout, mask, or constant shared between Java (`Frame`, `InstanceMask`) and Slang (`frame.slang`, `terrain.slang`) must cross-reference its counterpart in comments, with its size in bytes where Java has it as a constant (`WarpSettings.SIZE_BYTES`).
- **A packed format has one owner on each side**: The bits of a word that Java writes and Slang reads are named constants in one class of `client/data` and one module (`GreedyMesh`, `GreedyQuad` in `greedy_mesh.slang`), which also do the packing and unpacking. A builder, a pass and a debug view call those, and none of them shifts by 8 and masks with 15 itself.
- **One shader per pass, whatever the format**: An image that is `RGBA8` in one mode and FP16 in another is declared `[[vk::image_format("unknown")]]` and written by the same shader; the device has `shaderStorageImageWriteWithoutFormat`. No `_hdr` copy of a pass.
- **A pass that also runs without a world** (in the menu, at the swapchain) takes no set 0: `ComputePipeline.standalone` with push constants.
- **Slang mistakes that compile without a warning**: A module-level variable without `static` becomes a uniform. Choose between two values with `select(condition, ifTrue, ifFalse)`, as `lerp` with a boolean still multiplies the side it drops and passes its NaN on, and wrap a vector comparison in `all()` or `any()`. `{}` on a struct of another module leaves its non-public members undefined: give it a `public __init()`. Imports aren't passed on, so each file imports what it uses.
- **Keep the header line that says where a shader's code comes from** (Complementary Shaders, a file under another licence) when moving or rewriting it.

## What the Player Sees

- **Every visible effect has its own switch**: a field in `SunflowerConfig` with a comment, a control in `SunflowerConfigScreen` (with `requires` if it depends on another), and a name and `.desc` in `en_us.json`. Experiments are off by default and say "Experimental". Plumbing that other effects stand on needs no switch. Propose removing a switch before doing it.
- **Nothing depends on the distance from the camera**: No light or effect that only exists within reach of the player and pops in or out as they move. Use structures in world space, and cap a budget per world cell.
- **The game's code knows no desktop or OS tools**: What it can't learn through Vulkan or Minecraft is a setting (`paperWhite`, `peakBrightness`), not a call to `kscreen-doctor`. Test scripts may use the desktop.
- **F3 and report lines** are `Full name: numbers with units`, as terse as vanilla's own (`Frame Pacing: 0.24ms off, 0.42ms worst, 0 late`), grouped by topic after an empty line, without abbreviations a player wouldn't know, and without what vanilla's F3 already shows.
- **Our own screens look like vanilla's**: its sprites, fonts and panels, not a developer overlay.
