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
- **Cap test & benchmark runs**: Use `-Psunflower.scenes=<list>` to run only the affected scene group(s) during iteration instead of the full suite. Keep benchmarks to a single short before/after pass (at most ~5 minutes total, never multi-pair 20+ minute sweeps unless explicitly requested), and stop early rather than letting a run drag on.
- **Benchmark on real 3D worlds**, never superflat.

## Clean Java Code Rules

Write Java that reads cleanly top-to-bottom without unnecessary ceremony:

- **Prefer early returns and guard clauses over nesting**: Return or `continue` early for empty/inactive/invalid cases so the main path stays at low indentation.
- **Separate logical clumps with blank lines**: Inside methods, group related statements into short, cohesive blocks separated by a single blank line (e.g. validation/setup, core work, recording/cleanup). Avoid both unbroken walls of code and blank lines between every line.
- **Avoid micro-functions — inline trivial logic**: Splitting along real, substantial phase boundaries (`prepare`, `record`, `write`) is fine, but do not fragment code into tiny (<3 line) single-use helpers that force jumping around to read linear flow. Keep trivial steps inline.
- **Use clean abstractions where they simplify the renderer**: This is a rendering engine, so clear abstractions (render passes, GPU resource wrappers, pipeline/scene interfaces, geometry sources) are encouraged whenever they keep ownership, Vulkan state, and extension points clean and readable.
- **Use clear, concrete names**: Name variables and constants for what they mean, including units where ambiguity hurts (`sizeBytes`, `quadCount`, `scratchAlignment`). Replace magic numbers with named `private static final` constants.
- **Don't alias library or Vulkan constants**: Use `VK14.VK_*`, `KHR*.VK_*`, and other library constants directly (or via `import static`) instead of re-declaring them under shorter `private static final` alias names. Reserve `private static final` for actual magic numbers or domain constants.
- **Comments explain *why*, not *what***: Keep Javadoc brief and focused on invariants (thread affinity, ownership, coordinate space, Vulkan layout). Do not write comments that restate the next line of code.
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

## Vulkan & Slang Safety Rules

- **Vulkan 1.4 is required**: `VulkanInstanceMixin` raises vanilla's instance to 1.4 and `VulkanBackendMixin` turns away older devices. Use core commands (`VK12`–`VK14`) and don't write fallbacks for older versions.
- **Enable features through their own structs**: List new ones in `RayTracingFeatures`. Never chain `VkPhysicalDeviceVulkan13Features` or `VkPhysicalDeviceVulkan14Features`, which repeat the features of structs that vanilla already chains (`VUID-VkDeviceCreateInfo-pNext-06532`).
- **Name barriers after the work they separate**: Add a method with exact synchronization2 stages and accesses to `Barriers`. Use `full` only where our commands meet vanilla's.
- **Push the descriptors of a pass**: Only set 0 (`SceneBindings`), whose texture array is too large to push, has a descriptor pool. Everything else goes through `PassDescriptors`.
- **Treat 64-bit GPU device addresses as unsigned**: Addresses on RADV can have bit 63 set. Align with bitmasks (`SunflowerVulkanContext.alignScratch`), never signed division or `< 0` checks, and log with `Long.toUnsignedString`.
- **Always pass explicit element counts**: Never derive draw, instance, or section counts from padded/aligned buffer byte sizes.
- **One shared `RayQuery` per Slang shader**: On RADV, each additional `RayQuery` variable significantly slows the entire shader. Reuse a single `inout RayQuery<RAY_FLAG_NONE>` across primary and secondary rays.
- **Keep mirrored CPU/GPU structs tightly documented**: Any buffer layout, mask, or constant shared between Java (`FrameUniforms`, `TlasBuilder`) and Slang (`frame.slang`, `terrain.slang`) must cross-reference its counterpart in comments.
- **Keep `git` history clean**: Commit cohesive, buildable units with clear messages; do not commit unless explicitly asked (or pre-approved for a long-running, large-scope unattended job), and never push unless explicitly asked.
