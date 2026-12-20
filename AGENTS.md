# Sunflower — Agent & Contributor Guide

Sunflower is a Java 25, Vulkan 1.4 + Slang hardware ray-tracing mod for Minecraft 26.3 (Fabric).

## Architecture

- **Standalone on vanilla Vulkan (`RenderPearl`)**: Hooks directly into Minecraft 26.3's native Vulkan backend (`VK_KHR_ray_query` + `VK_KHR_acceleration_structure`).
- **Primary ray tracing**: Bypasses vanilla world draws, traces primary rays into the TLAS, and copies color and reverse-Z depth back to vanilla's main target so vanilla overlays, block outline, hand, and HUD draw on top.
- **Slang shaders**: Shaders live in folders by topic under `src/client/shaders/`, entry points end in `_pass.slang`, and they compile to SPIR-V 1.5 with `slangc` via Gradle.
- **HDR output** (`client/render/hdr`, off by default): HDR10 or scRGB on vanilla's swapchain. Vanilla's 8-bit main target gets a backdrop of the picture, and its blit to the swapchain gets what `HdrOutput` puts together from both.
- **Denoising**: NVIDIA NRD's RELAX for diffuse light and reflections and SIGMA for soft sun shadows, called from Java through FFM (`client/nrd`, no C++ of ours). `shell.nix` builds the library from `nix/nrd.nix`. TAA and FXAA smooth edges. Upscaling and frame generation are experiments behind one interface per vendor (`Upscaling` in `client/render/upscale`, `FrameGeneration` in `client/render/framegen`, off by default): FSR 4 and FSR 3.1 (`client/fsr`, `nix/linux/fsr4up.nix`, `nix/linux/fsr4fg.nix`, `nix/linux/fsr3.nix`), and DLSS, which has never run (`client/dlss`, `nix/linux/ngx.nix`, `nix/windows/ngx.nix`). `nix/natives.nix` makes one folder of all vendors' libraries per system, which the dev shell uses and `linuxJar` and `windowsJar` pack into the mod (`client/natives`); nothing has run on Windows yet.

## Documentation

Keep these files current whenever features, architecture, or known gaps change:

- `docs/features.md` — what is implemented today.
- `docs/architecture.md` — frame flow, package responsibilities, Vulkan invariants, and shader pipeline.
- `docs/limitations.md` — current visual, memory, performance, and testing gaps.

How to write them:

- **Put text where its topic already is**: A feature's section goes next to its neighbours in the order of the frame, never at the top or the end of the file because it is the newest. `docs/architecture.md` also has lists that every addition belongs in: the package tree, the mixins, the classes of each package, the shader passes, and the number of options.
- **Say what is, in the present tense**: No "now", "new" or "was changed"; the history is in `git log`. Plain sentences in the words the code uses.
- **Only numbers that were measured**, with the GPU, the resolution and the scene. For anything else write that it hasn't been timed or hasn't run (DLSS, Windows and scRGB never have: the development machine is an AMD GPU on Linux).

## How to Work

- **Read the neighbours first**: Before adding a class, a pass or a shader, read the nearest existing one and build the new one the same way: the same words (`picture`, `traced`, `shown`, `backdrop`, `finished frame`), the same lifecycle (`beginFrame`, `record`, `release`, `close`), the same kind of Javadoc. The code is valued for being consistent, more than for any single rule below.
- **One feature at a time, one commit each**: Commit cohesive, buildable units with clear messages: a subject that says what the commit does, and a body of plain sentences on what the code does and why. Do not commit unless explicitly asked (or pre-approved for a long-running, large-scope unattended job), and never push unless explicitly asked. So when a feature is finished and verified, say so and ask whether to commit it before starting the next. Several features in one uncommitted tree share files and have to be pulled apart by hand afterwards.
- **Find the cause before working around it**: When something fails next to your change, reproduce it without the change before blaming the change. An FSR 4 validation error was once put down to HDR and "fixed" by forcing FSR 3.1, though it had been there in SDR all along.
- **No silent fallbacks**: What can't run stays off and says why where the player reads it (`whyNot`, `DeviceReport`, the settings screen). Never swap in another vendor, mode or format quietly.
- **Leave nothing behind**: Remove the first attempt when a second replaces it, and with it its files, fields, parameters, imports, system properties and environment variables. Take temporary measuring code out again. Nothing is kept "for later".
- **A cleaner design is reason enough**: "No faster" does not decline a change that makes the code or the structure simpler. Decline for a real cost: slower, riskier, a changed look, untestable, or worse code.
- **The user plays the game from this working tree**, often while you work, and a GPU hang in any run resets their desktop. Keep the tree runnable at every moment, keep a new GPU path off by default until it has passed a validated run, and check `pgrep -af java` before starting a game: if one is running, ask, never kill it.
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
- **Read a validated run by its error lines**: Count `/ERROR]` in the log, not `VUID`: synchronization hazards read `WRITE_AFTER_READ hazard detected` and name no VUID. The one line that every game test has is vanilla's `Illegal option value 0 for Anisotropic Filtering`.
- **A "5s timeout reached when waiting for VK semaphore" under validation is rarely a GPU hang**: The layer skips a submission that it reports a hazard for, and its semaphores are never signaled. Fix the first error a few seconds earlier in the log.
- **Cap test & benchmark runs**: Use `-Psunflower.scenes=<list>` to run only the affected scene group(s), and never the full suite unless asked. Keep benchmarks to a single short before/after pass (at most ~5 minutes total, never multi-pair 20+ minute sweeps unless explicitly requested), and stop early rather than letting a run drag on.
- **Benchmark on real 3D worlds**, never superflat.

### Game Tests

- **A feature gets a scene group of its own** (`HdrScenes extends SceneGroup`, an entry in `Scene` of `SunflowerGameTest`) rather than more steps in another feature's group, so that `-Psunflower.scenes=` can run it alone.
- **Check state, not only pictures**: Throw an `AssertionError` where the game can tell that something is wrong (the output that is in use, the generator that ran, presents per second), and take screenshots for what only eyes can judge. A comment says what each step is there to prove.
- **One source for each test switch**: A Gradle property that `build.gradle` hands on as `-Dsunflower.*`, or the variable that the harness sets anyway (`RT_HDR`). Not a second variable for the same fact.

## Clean Java Code Rules

Write Java that reads cleanly top-to-bottom without unnecessary ceremony:

- **Prefer early returns and guard clauses over nesting**: Return or `continue` early for empty/inactive/invalid cases so the main path stays at low indentation.
- **Separate logical clumps with blank lines**: Inside methods, group related statements into short, cohesive blocks separated by a single blank line (e.g. validation/setup, core work, recording/cleanup). Avoid both unbroken walls of code and blank lines between every line.
- **Avoid micro-functions — inline trivial logic**: Splitting along real, substantial phase boundaries (`prepare`, `record`, `write`) is fine, but do not fragment code into tiny (<3 line) single-use helpers that force jumping around to read linear flow. Keep trivial steps inline.
- **One job per class, in the package of its topic**: `HdrDisplay` picks the swapchain's format and `HdrOutput` records the passes; they began as one class in `render/post`. A feature gets a package of its own under `render/` (`hdr/`, `framegen/`, `upscale/`) instead of growing a neighbour's.
- **Extend what exists instead of adding a twin**: A second format or mode goes into the pass that is there, as a field of its settings (`PostSettings.headroom`), not into a copy of the class or shader with a suffix. Two passes that read the same inputs and write the same image are one pass.
- **A named factory or an enum instead of a boolean parameter**: `ComputePipeline.onFirstUse(...)` and `ComputePipeline.standalone(...)`, not `new ComputePipeline(..., true, false)`. Likewise two methods for two steps (`reloadShaders`, `pollShaderReload`), not one with a mode.
- **Keep platform and vendor differences in one named place**: A feature set of its own (`RayTracingFeatures.FSR_4_ON_LINUX`) and one check (`FsrVersion.checkDevice`), not `Platform.get()` ternaries inside what all platforms share.
- **Keep the public surface small**: Don't open up a class's inner steps for one caller. If a caller has to finish something for a class (`ctx.pipelines.finishReload(true)` in the renderer's `close`), that belongs inside the class.
- **Use clean abstractions where they simplify the renderer**: This is a rendering engine, so clear abstractions (render passes, GPU resource wrappers, pipeline/scene interfaces, geometry sources) are encouraged whenever they keep ownership, Vulkan state, and extension points clean and readable.
- **Use clear, concrete names**: Name variables and constants for what they mean, including units where ambiguity hurts (`sizeBytes`, `quadCount`, `scratchAlignment`). Replace magic numbers with named `private static final` constants.
- **Don't alias library or Vulkan constants**: Use `VK14.VK_*`, `KHR*.VK_*`, and other library constants directly (or via `import static`) instead of re-declaring them under shorter `private static final` alias names. Reserve `private static final` for actual magic numbers or domain constants.
- **Name methods for what they do**: `recordCreation`, `encode`, `chooseFormat`, where `measured` and `encodePicture` stood before. No abbreviations beyond the ones the code already has (`ctx`, `cb`, `tlas`).
- **A limit or default lives once**: in the class that applies it (`HdrDisplay.MIN_PAPER_WHITE_NITS`), and the settings screen, the config comment and the shader take it from there or name it.
- **Comments explain *why*, not *what***: Keep Javadoc brief and focused on invariants (thread affinity, ownership, coordinate space, Vulkan layout). Do not write comments that restate the next line of code.
- **Every class says what it is**: A class Javadoc of a few lines on what it is for and what it owns. A field, parameter or return value whose meaning isn't in its name and type gets a line: the unit, the format, the coordinate space, what `null` or 0 means, who orders the barriers.
- **Say which thread**: Everything is the render thread's unless its Javadoc says "Any thread". What a worker touches is a snapshot (`List.copyOf`) or thread-safe (`LongAdder`), never a collection that the render thread changes meanwhile.
- **Numbers for people are rounded and carry a unit**: `41.7 ms`, not `41.701879`, formatted with `Locale.ROOT`. That goes for logs, F3 and reports.
- **Format as the files are**: 4 spaces, no tabs, at most 120 columns, in Java and Slang.
- **Avoid global `static` state and static utility methods**:
  - Reserve `static` for constants (`private static final`), clear factory methods (`SunflowerBuffer.hostVisible(...)`), and the rare singleton entry point required by Minecraft/Fabric hooks (`SunflowerRenderer.instance()`).
  - Never mix static and instance APIs on the same class: if a class is instantiated (like `SunflowerVulkanContext` or `SunflowerRenderer`), expose its behavior as instance methods on that object rather than static helpers or static facades.
  - Prefer giving state and operations an owning object (e.g. `FrameUniforms`, `SunflowerVulkanContext`) over static utility classes.
- **Default to immutability and modern Java 25**:
  - Mark classes and fields `final` unless subclassing or mutation is required.
  - Use `record` for small value carriers (`Event`, `Build`, `SectionBlas`).
  - Use `var` when the type is obvious on the right-hand side (e.g. LWJGL `calloc` calls); spell out the type when it helps the reader.
  - Always scope `MemoryStack` and temporary native allocations with `try`-with-resources (`try (MemoryStack stack = MemoryStack.stackPush())`).
- **Keep resource lifecycles explicit**: Classes owning GPU handles implement `AutoCloseable`, release resources through `SunflowerVulkanContext.queueForDestroy`, and guard against double-close or null handles.
- **Mixins stay thin**: One lies in the package of the class it changes, its methods are `sunflower$` and a verb, and its Javadoc says why vanilla's behaviour has to change there. It asks one of our objects and hands vanilla's values on (`renderer.hdr().drawsVignette()`); conditions and state live in our classes. Without a renderer, or with it inactive, vanilla does what it always did. Register it in `sunflower.client.mixins.json`.
- **Vendor libraries are called from Java through FFM**: No C or C++ of ours, also not as a shim. Offsets of their structs are constants named after the C fields, checked once against the real headers with a throwaway compile that isn't committed.

## Vulkan & Slang Safety Rules

- **Vulkan 1.4 is required**: `VulkanInstanceMixin` raises vanilla's instance to 1.4 and `VulkanBackendMixin` turns away older devices. Use core commands (`VK12`–`VK14`) and don't write fallbacks for older versions.
- **Enable features through their own structs**: List new ones in `RayTracingFeatures`. Never chain `VkPhysicalDeviceVulkan13Features` or `VkPhysicalDeviceVulkan14Features`, which repeat the features of structs that vanilla already chains (`VUID-VkDeviceCreateInfo-pNext-06532`).
- **Name barriers after the work they separate**: Add a method with exact synchronization2 stages and accesses to `Barriers`. Use `full` only where our commands meet vanilla's.
- **Push the descriptors of a pass**: Only set 0 (`SceneBindings`), whose texture array is too large to push, has a descriptor pool. Everything else goes through `PassDescriptors`.
- **Treat 64-bit GPU device addresses as unsigned**: Addresses on RADV can have bit 63 set. Align with bitmasks (`SunflowerVulkanContext.alignScratch`), never signed division or `< 0` checks, and log with `Long.toUnsignedString`.
- **Always pass explicit element counts**: Never derive draw, instance, or section counts from padded/aligned buffer byte sizes.
- **One shared `RayQuery` per Slang shader**: On RADV, each additional `RayQuery` variable significantly slows the entire shader. Reuse a single `inout RayQuery<RAY_FLAG_NONE>` across primary and secondary rays.
- **Keep mirrored CPU/GPU structs tightly documented**: Any buffer layout, mask, or constant shared between Java (`FrameUniforms`, `TlasBuilder`) and Slang (`frame.slang`, `terrain.slang`) must cross-reference its counterpart in comments, with its size in bytes where Java has it as a constant (`FrameWarpPass.SETTINGS_BYTES`).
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
