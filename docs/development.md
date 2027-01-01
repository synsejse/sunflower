# Running Sunflower

Enter the development shell with `nix-shell` or `nix develop`. It provides Java 25 and `slangc`, builds the libraries for
denoising, upscaling and frame generation, and fetches NVIDIA's shader headers.

| Command | Purpose |
| --- | --- |
| `./gradlew build` | Build Sunflower |
| `./gradlew runClient` | Start Minecraft with Sunflower |
| `./gradlew linuxJar windowsJar` | Build the jars that bring the libraries of their system along |
| `./gradlew runLinuxJar` | Start Minecraft with the Linux jar in place of the built classes |
| `./gradlew compileShaders` | Recompile shaders, then press F10 in the client to reload them |
| `./scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation -Psunflower.scenes=foliage` | Render one scene group with Vulkan validation in a temporary world |

Game tests save screenshots in `build/sunflower-m1/`. The headless script also works with `runClient`.

With `RT_SOFTWARE=1` before it, the headless script has the game render on the CPU with Mesa's software driver.
That is slow, but it shows what only works on the driver of the GPU at hand. `RT_HDR=1` gives the game an HDR10 surface,
which the scene group `hdr` needs.

The scene groups `upscaling` and `frame_generation` go through every vendor's upscaler and frame generator that the GPU
can run, and say in the log why they leave one out. Upscaled pictures have to match a long exposure, also while the
camera moves, and generated pictures the traced frame halfway. Run these two first on another vendor's GPU.

## Gradle options

| Option | Effect |
| --- | --- |
| `-Psunflower.validation` | Enable Vulkan validation, including synchronization checks |
| `-Psunflower.gpuValidation` | Enable GPU-assisted validation instead. It looks into the shaders for reads outside of buffers and rays that start nowhere, which some GPUs forgive and others hang on. The first start takes minutes, and a frame takes seconds. So the game tests `warp`, `hdr` and `diagnostics` fail, which go by time, and so does `post` on a Radeon, where the kernel stops its picture of 2560×1440. |
| `-Psunflower.mute` | Mute audio (automatic for game tests) |
| `-Psunflower.world=<name>` | Open a save directly with `runClient` |
| `-Psunflower.profile` | Log GPU time per pass |
| `-Psunflower.scenes=<a,b>` | Limit game tests to the named scene groups |
| `-Psunflower.hdrGenerator=<generator>` | Choose the frame generator of the `hdr` game test (`FSR_3` by default) |
| `-Psunflower.references` | Have game tests take a long exposure of every picture too, and log how far the two are apart. Takes several seconds per picture. |
| `-Psunflower.benchmark` | Measure GPU times at 1920×1080 in game tests. Omit `-Psunflower.validation` for timings. |

## Lost devices

When the GPU hangs, vanilla's crash report lists the parts of the frame that it had begun and finished. Sunflower names
its passes there (`Gpu.checkpoint`), so the one that hung comes right after the last that finished.
On Linux, `RADV_DEBUG=hang` has the driver write down more, and `journalctl -k` shows whether the kernel reset the ring.

## Slow shaders

`-Psunflower.profile` tells how long each pass takes. The time of passes that trace rays depends a lot on how many
threads run at once, and that on the registers that a thread needs at the worst point of the shader. On a Radeon RX 9060
XT, `gi_diffuse_pass.slang` went from 7.0 to 5.4 ms with the same picture when that fell from 125 to 94.

- **Read them**: `RADV_DEBUG=shaderstats,nocache` makes RADV print the statistics of every shader that it compiles.
  `Pre-Sched VGPRs` is the worst point, and `Subgroups per SIMD` how many groups of 32 threads fit.
- **On NVIDIA**, `VK_KHR_pipeline_executable_properties` has them. A `Shared Memory Size` in a shader that declares no
  `groupshared` memory is what didn't fit into registers. An RTX 5080 took 10.2 ms instead of 2.7 ms for
  `restir_pt_initial_pass.hlsl` with 6 kB of it, which came from slangc inlining all functions.
- **Find the worst point**: Take out one part of the shader at a time and see when the number falls.
- **Lower them**: Whatever is needed after a ray stays in registers while the ray is traced. Work out what comes next
  first, and keep only that.

## Distant terrain

Gradle takes the storage out of [Voxy 0.2.21-beta](https://modrinth.com/mod/voxy/version/5tsTC1sY) and gives it to
`runClient` and `runClientGameTest`. Enable **F9 → Performance → Scene → Distant Terrain**. A singleplayer save fills
Voxy's local cache by itself, and on servers exploring does. Vanilla's render distance sets the full-detail range.
**Distant Terrain Radius** sets the outer range from 8 to 256 chunks (64 by default), and **Distant Terrain Detail** how
far single blocks show. The `distant_terrain` game test uses a temporary world and cache.

Sunflower's own jars come without it, as Voxy's author reserves all rights, and `runLinuxJar` shows the game like that.
For a separate Minecraft installation, `./gradlew voxyStorage` builds `build/voxy/voxy-storage-0.2.21-beta.jar` to put
beside Sunflower. Leave out the regular Voxy client, which forces OpenGL, and Sodium: Sunflower needs vanilla's Vulkan
chunk meshes.
