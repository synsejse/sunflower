# Current Limitations

This document tracks known gaps, visual rough edges, and unverified areas on `main`.

## Missing World Elements

- **Ender dragon**: A dying one doesn't dissolve as in vanilla.
- **Off-screen block entities**: Vanilla only extracts block entities from visible sections, so a chest or banner behind the camera casts no shadow into view.
- **Modded moving blocks**: Pistons and falling blocks are meshed through vanilla's block renderer, so models that only exist through Fabric's renderer API fall back to their vanilla parts. Other mods' custom feature renderers still draw with vanilla, on top of the traced image.
- **Text on top**: Sign text and name tags are drawn by vanilla with its own light levels, so they neither receive traced shadows nor appear behind traced glass as if tinted by it.
- **Flat air**: The sky doesn't change with the camera's height.
- **Modded dimensions**: Those without a skybox count as the Nether, whatever they look like. Night vision, the void's darkness, and the fog of the wither and the dragon fight have no effect.
- **Eight translucent layers**: Whatever lies behind the eighth translucent surface of a pixel, such as in dense smoke, is drawn without those farther away. Only the nearest 3 get a traced reflection, the others reflect the sky alone.

## Anti-Aliasing

- **A softer picture**: TAA and FXAA together take some sharpness from distant textures. Sharpening is twice as strong with TAA to make up for part of that. Neither applies to an upscaler's picture.
- **Fast things are rougher**: What moves by 8 pixels per frame or more keeps less of its average, so that it leaves no trail. Surfaces that have just come into view have the edges of a single frame, which only FXAA smooths.
- **Tiny lights can still shimmer** when the camera moves. If a flame covers only a few traced pixels, its brightness can vary before bloom, especially with upscaling. The glow follows those changes.
- **Water and glass move with what lies behind them**: They have no motion of their own, so waves and reflections in them are softened while the camera moves.
- **What vanilla draws isn't smoothed**: Text, outlines, and the HUD come after the traced picture.

## Fog & Volumetrics

- **Light in the air lags**: Changes that neighboring cells disagree on, such as a moving shadow edge, can still take time to settle. The averaging window reaches 32 frames for glow and 16 for shafts. What comes into view at the edges of the screen starts out from 4 samples.
- **Shafts are a little soft**: The grid that holds them has a cell for every 8×8 pixels, and slices up to 6 blocks deep at a distance. Very thin shafts blur into each other, less so at high resolutions.
- **The grid takes memory**: 32 bytes per cell, which is 118 MB at 2560×1440.
- **Reflections of opaque surfaces have no fog**: They and indirect light see distant terrain without haze and without any translucent surface, so a polished floor doesn't show the water or glass above it. Reflections in water and glass have haze, but no lightshafts, storm, or beams.
- **One medium per view**: Fog depends on what the camera is in. From below, the air behind a water surface has none.
- **Volumetrics know one depth per pixel**: They are marched for every other pixel of every other row, so thin things like distant grass may take the volumetrics of the nearest depth nearby.
- **Caves are judged at the camera**: As in Complementary, cave fog depends on the camera's sky light and its depth below Y = 61.9. A cave inside a mountain above that has none, and neither has a tunnel seen from outside.
- **Clouds settle over 16 marches**: That takes 64 frames. Until then, what comes into view at the edges of the screen and from behind something is a little grainier. While flying through the clouds at speed, near ones stay that way, and while turning, distant ones get slightly softer.
- **Cloud shadows are those of a flat layer**: They take the cloud's density at one point in the middle of the layer, so they don't know how tall a cloud is, and there are none while the sun or moon stands lower than 6°. How dark they are, 70 % at most, is this renderer's own choice. No picture of the tests shows a cloud together with its shadow, so that they line up follows from the code alone.
- **Clouds drift as one**: The wind moves the finer octaves of their noise more slowly than the largest one, which the average over time follows. That smooths their finest wisps at low frame rates.
- **Scene-aware lightshafts read the heightmap**: Complementary looks into its shadow map to find out whether the camera stands under a canopy. Here the world's heightmap says so, which doesn't know glass from stone and gives water no extra weight. After a teleport the shafts are at their new strength at once.
- **Smoke loses its wisps with distance**: A slice of the air grid only shows features of the smoke that are as long as itself. The finest of its three octaves is gone 7 blocks from the camera, and the middle one after 63. Sampling them there anyway made the smoke flicker while flying forwards or backwards.
- **Colored light fog is an approximation**: Complementary floods a grid with light. Here each emitter has the glow that this would settle at in open air. Glow doesn't creep around corners, large lakes of lava may glow up to 1.4 times as much, and held lights and those of entities have no glow, the former as in Complementary.
- **Noise jumps**: Smoke, storm, and beams jump once an hour. World positions repeat every 64,000 blocks, starting at 32,000, where only the End's beams show a seam.

## Lighting & Shading

- **Light is split up differently**: Complementary adds sun and ambient light before it decodes both. Ray-traced shadows need them apart, so the sun counts for what it adds to that sum. Where light bounces more than in Complementary, the result differs on purpose.
- **The radiance cache has coarse cells**: All of half a block or more share one light, which rays of diffuse light even out and the picture never shows directly. Reflections that are neither sharp nor very blurry may show faint steps in the indirect light of what they reflect.
- **The radiance cache only knows what rays meet**: Places that have just come into view or range count as unknown until they have 16 samples, which takes most of them one to three frames and those that few rays meet longer. Until then they use vanilla's sky light level for further bounces, as everything does with the cache turned off. Rays of diffuse light take a cell from its first sample on. Where it has none, vanilla's light levels stand in, so no sunlight bounces from there: after a turn of 180° by day the picture is 1 % darker in the first frame and 0.3 % ten frames later.
- **Bounced light goes out a little late**: When a lamp is broken, what it lit directly is dark in the next frame. Places that it only reached by way of other surfaces follow within about 30 frames, as the radiance cache has to forget it. A block that shuts light out is itself new to the cache and takes up what the others still hold, so that fades a little slower. Without `lightChangeDetection` the direct light fades over several frames too.
- **Some changes of light aren't noticed**: A lamp behind a door that opens, or behind a block that is broken, only shows where pixels had picked it while it was hidden, which near none do, and a mob or dropped item that starts to glow doesn't show at all. Their light then arrives over about 20 frames, as all of it did before. Daylight and bounced light have no such check; they rely on RELAX's own.
- **A carried torch shortens the memory of light**: Its light changes everywhere with each step, the more per frame the lower the frame rate, so the denoiser and the reservoirs average fewer frames around it. No added noise showed at 8 frames per second.
- **Some light takes a moment to go out**: Where only few rays find a lamp, the radiance cache can't tell at once that it is gone, and lets its light fade over some 48 samples instead.
- **Entities get light, but don't pass it on**: Surfaces next to them find them lit by a single bounce and the indirect light of the ground below them, as the radiance cache leaves out everything that moves. Something that flies more than 3 blocks above known ground falls back on vanilla's sky light level.
- **Relief never catches light from behind its face**: Raised edges of a texture only turn towards lights that the block's own face can see, so a wall at a grazing angle to the sun loses the lit edges just as the sun passes behind it.
- **Materials are guessed from colors**: Integrated PBR+ works on vanilla's textures and those that resemble them. Resource packs with other colors may make the wrong texels shine or glow. Their own PBR maps (LabPBR) aren't read, and blocks of other mods are matte.
- **Which texels glow is a guess**: Bright texels of light-emitting blocks without a material glow, dark ones don't, which also lights up pale parts that shouldn't.
- **Light on water and glass is soft**: Lamps, bounced light, and the sun inside of water reach them through cells of half a block and more, so shadows of lamps have no sharp edges there, and what shades water for a moment (a mob, the player) shows late and blurred. Rays to the sun aren't bent at the surface: at a low sun, a shadow reaches about three times as far under water as it should. Without `Light on Water and Glass`, and for a frame or two on water that has just come into view, a shadow lies on the surface with a sharp edge. Particles, held items, and mobs in reflections still take vanilla's light levels.
- **Lights dim at shadow edges for a moment**: ReSTIR's reuse assumes that neighbours and the previous frame see the same lights. The final shadow ray prevents leaks, but near the edges of shadows with several lights the result can be a little too dark, and a moving shadow may trail by up to 20 frames.
- **Indirect light lags behind**: When something other than the clock changes the light, half of the old one is still there after about 14 frames. A solid block that comes in between is noticed within 4 frames, but mobs and leaves are not.
- **Vanilla light beyond the grid**: Emissive blocks farther than 128 blocks away, or 64 up or down, light their surroundings through vanilla's block light levels, with a fade over the last 16 blocks, and don't glow.
- **Lights of entities**: At most 31 within 64 blocks at a time, the strongest near the camera. Fireworks and modded entities that don't burn give none.
- **Hands are only seen directly**: The player's hands and what they hold are missing from shadows and reflections, where the player's whole body takes their place, and they don't shade or light each other, apart from the glow of a held light. That one comes from a fixed side, whatever the item looks like. Names on held maps are still vanilla's.
- **Hands are in the light at the camera**: All of a hand gets the same light, by the way that each surface faces, so the edge of a shadow doesn't run across it; the hand fades into the shadow as the camera enters it, within about 0.15 s. That light is nine numbers per color, which is exact enough for what a matte surface reflects, but a shiny item mirrors only a blur of its surroundings, and a lamp shows on it as a soft glow.
- **No fog or anti-aliasing passes on hands**: They are drawn after the picture is finished, so neither the temporal anti-aliasing nor FXAA or the sharpening touch them. Four rays per pixel smooth their edges instead. Under water they get the water's tint but not its fog. Only hands that hold a light have bloom, which is their own: it is added to the finished picture instead of the scene's light, so over a bright background it is a little stronger than the picture's bloom would be, and the world's bloom doesn't reach over the hands.
- **Emissive blocks need a mesh**: A section's lights appear once vanilla has meshed it, so those behind the camera may come in later than the ones in view while a world loads.
- **Reflections in water and glass aren't denoised**: They are sharp, so only what little noise their light has remains, which TAA averages.
- **Soft shadows on leaves and grass are grainier**: SIGMA blurs across one surface at a time, and those of foliage are a few pixels large. TAA takes most of that grain away. Behind several things at different distances, a shadow has the softness of the nearest one. Shadows in the air, on translucent surfaces, and in reflections stay sharp.
- **Denoised light softens and lags**: Edges of the shadows of lamps get slightly softer. Light that changes without the clock and isn't noticed as a change of a lamp's light (see above) fades over up to half a second, on top of ReSTIR's own delay. While the screen wobbles from nausea, the denoiser assumes a straight picture.
- **Denoiser availability.** The Linux and Windows jars include NRD. A missing or incompatible library leaves light noisy and sun shadows sharp. F3 reports that NRD is unavailable and System & Compatibility shows the loader error.
- **Finding changes of light costs 0.3–0.5 ms** at 2560×1440 (0.1–0.4 ms for the comparing pass, more where shadow rays cross stained glass, and 0.1–0.2 ms for the confidence), and about 4 MB.
- **Denoising is expensive**: RELAX takes 3.0 ms and SIGMA 0.9 ms of a frame at 1920×1080 with the frame warp's margin of 8 % (RX 9060 XT), and they take about 109 and 34 MB at 1280×720.
- **Wind**: Foliage further away than 48 blocks stands still, as does what exceeds 262,144 quads. Lava doesn't wave.
- **Puddles**: Entities don't keep the rain off the ground below them, and drops only make rings within 24 blocks. Their rays take up to 2 ms at 2560×1440 when wet ground fills the picture, and while it rains the G-buffer pass is 8 % slower everywhere, as it fits fewer waves at a time.
- **Eye adaptation goes by fixed values**: What counts as usual brightness is one number each for day, night, rain, caves, the Nether, and the End, not for every biome. A picture full of snow gets a little darker, and one full of dark leaves a little brighter. It changes all of the picture at once, so a window in a dark room gets brighter along with the walls.
- **Nebulae don't color the clouds**, only the aurora does.
- **Bright colors change their hue**: The tone curve bends each channel on its own, so lava and torch flames turn yellow, redstone orange, soul fire cyan, and portals pink as they get brighter. `Keep Hues` undoes that, but for the whole picture: sunlit yellow leaves turn orange with it, and lava no longer looks hotter where it is brighter. It is 0 % by default, and no value between has been judged by eye.
- **Shadows on foliage ignore the wind**: Plants and leaves in the shadow of a waving tree are shaded as if it stood still, while its shadow on the ground around them sways by up to a texel.
- **Translucent and glowing entities**: Slimes' outer layer, smoke, flames, and beacon beams cast no shadows. Particles are lit as if facing up, whichever way they are seen.

## HDR Output (experimental)

- **Never seen on a display by a test**: The game test runs on gamescope's HDR10 surface, which is no display (`nix-shell --run 'RT_HDR=1 scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation -Psunflower.scenes=hdr'`). It checks the HDR10 swapchain, generated frames and the switch back to SDR. The night sky check counts pixels above paper white in the brightness view and checks the same highlights in SDR. Without HDR support, the test checks that the renderer reports why it stays in SDR. It cannot measure light from the display. scRGB, Windows, and a window that moves to another display haven't run. How the picture looks on a real display has only been judged by eye.
- **Paper white and peak are set by hand**: Nothing is read from the display or the desktop.
- **Everything vanilla draws stays at paper white**: hands, HUD, menus and overlays. Screenshots are vanilla's and show the 8-bit backdrop.
- **Overlays over highlights**: A pixel that vanilla has drawn on, however faintly, shows what the 8-bit main target holds, so a highlight under a translucent overlay is cut off at paper white. A pixel that vanilla has drawn in exactly the backdrop's color gets the world's brightness instead.
- **Frame generation in HDR** has run with FSR 3.1 and with FSR 4 (`-Psunflower.hdrGenerator=FSR_4`, together with FSR 4 upscaling). DLSS has not. It takes two FP16 images instead of two of `RGBA8`, and one more pass that encodes the world picture.
- **The debug view** grades the picture for an HDR display while it is on, so an SDR display shows other colors than without it, by design.

## FSR 4 Upscaling (experimental)

- **One GPU family**: Only the network for Radeon RX 9000 is wired up. On Linux its library is neither AMD's nor supported by AMD; on Windows it is AMD's own DLL, which has never been loaded by the game. Elsewhere the setting does nothing.
- **Tested on one scene**: Stills and one flight over a canal by day at 2560×1440. At 67 % the picture is as sharp as with TAA and thin lines are cleaner, at 50 % a little softer, at 33 % clearly soft. Night, rain, caves, fast turns, the player's hands, and water from close up haven't been looked at.
- **No exposure for FSR**: It gets the scene's light as it is, before eye adaptation. Very dark or very bright scenes may suit its network less.
- **Noise is upscaled too**: The denoisers work on fewer pixels, so their grain and lag cover more of the screen.
- **Depth stays small**: What vanilla draws on top is hidden by the traced depth stretched to the screen, whose edges are coarser than those of the picture and move with the jitter.
- **Linux needs a recent Mesa**: Both FSR 4 libraries convert matrices through `VK_EXT_cooperative_matrix_maintenance1`, so a driver without it gets no FSR 4 and can use FSR 3.1. The libraries' shaders are changed for Vulkan's validation (`nix/linux/fsr4_spirv.py`); AMD's DLLs for Windows are not, and haven't been validated.
- **Costs about 1.5 ms** at 2560×1440, against 0.3 ms for TAA, and FSR builds its pipelines anew when the mode or the window's size changes, which hasn't been timed.
- **Device features for everyone**: A device that has what FSR needs gets it enabled even while FSR is off.

## FSR Frame Generation (experimental)

- **One GPU family**: As for FSR 4 upscaling, with a library that is neither AMD's nor supported by AMD on Linux, and AMD's own DLL, never run, on Windows. Elsewhere the setting does nothing.
- **Half a frame of delay**: Each traced frame waits for the generated picture before it. With the frame warp the traced frame still shows where the mouse pointed when the GPU was done with it, and the generated one lies between two such pictures, so it is half a frame older. Reading the mouse again for each picture as it is shown would need a warp at that moment, which the GPU has no time for while it traces the next frame.
- **Hands and the crosshair of F3 move at the traced rate**, like the HUD: they are taken from the traced frame and shown twice. The network finds them by how the finished frame differs from the world picture, so where a hand is as dark or as bright as the world behind it, a pixel of it may be moved with the world.
- **Glowing outlines and vanilla's post effects count as HUD**: Vanilla adds them after the world picture is taken, so the outlines of glowing mobs stay where the traced frame has them, and with an effect over the whole screen (as when spectating a creeper) the generated picture is the traced frame again.
- **What the warp makes up is moved like anything else**: The edges that come into view in a turn have no motion vectors of their own and get those next to them.
- **Refresh limit** is optional and needs a reported display mode. It uses whole traced frames per second. It cannot guarantee that every picture reaches the display.
- **Measured headless only**: The runs behind these numbers were headless (gamescope, X11) at 2560×1440, where the old metric measured wake-up lateness. F3 now measures queue call timing without access to physical scanout. The test supplied the frame warp angles. On a real display it has only been played, not measured: pacing under variable refresh, VSync, a resized window, and fullscreen are unknown.
- **Tested on one scene**: Stills, a flight, strafing, and turning over a canal by day, with and without upscaling and the warp. Generated pictures were sharp, with the HUD and the hand in place, and one between two frames turned 2.8° apart differed from a frame traced halfway by 3.7 of 255 on average, against 21 for either frame. Thin vines broke up into dots in a fast flight at 11 traced frames a second, where the two pictures are far apart. Night, rain, caves, water from close up, particles, and screens over the world haven't been looked at.
- **Costs about 2.2 ms** of a traced frame at 2560×1440 (RX 9060 XT), whatever the traced size: 2.1 for FSR and 0.1 for its inputs. Its 179 pipelines take about 3 s to build when the setting is turned on or the window's size changes.
- **Four more swapchain images** while the setting is on. A surface that can't have them gets no generated frames (a line in the log says so).
- **A barrier after every pass**: The library for Linux lets passes that clear a tensor's border share the barrier of the pass before, which Vulkan's synchronization validation reports wherever both write the same words. Ours is built without that (`nix/linux/fsr4fg.nix`), with 177 barriers a picture instead of 89 at 2560×1440. That costs 0.15 ms (2.09 ms instead of 1.94) and 0.02 of 75.8 traced frames per second.
- **Device features for everyone**: A device that has what it needs gets 64-bit integers and 64-bit image atomics enabled even while it is off.

## FSR 3.1 (experimental)

- **Tested on one scene, on one GPU**: A still, a flight, strafing, and a turn over a canal by day at 2560×1440 on an RX 9060 XT under Linux, at 67 %, 59 % and 50 %, with and without frame generation and the warp. The pictures were right, sharp when still and a little softer than FSR 4's in motion, with thin lines blurrier. Its cost hasn't been timed, and no other GPU has run it, though other GPUs are what it is for.
- **AMD's source, patched**: The Linux library is AMD's FidelityFX SDK 1.1.4 with `nix/linux/fsr3/linux.patch`, which AMD doesn't support. The patch fixes five faults of its Vulkan backend that showed up here; there may be more on other drivers.
- **Validation**: Clean with the layer's SPIR-V check on or off, no synchronization hazards. On Windows AMD's DLL keeps the fault that `nix/linux/fsr3.nix` fixes for Linux: with frame generation it frees image views that the frame before may still use (`VUID-vkDestroyImageView-imageView-01026`).
- **Everything said under FSR Frame Generation** about delay, hands, pacing, and swapchain images holds for FSR 3.1's too.
- **Device features for everyone**: A device that has 16-bit shader types and subgroup size control gets them enabled even while FSR 3.1 is off.

## Windows (never run)

- **Nothing has run on Windows**: The jar for Windows and its libraries are built or fetched on Linux (`nix/natives.nix`) and were only looked at: every library exports the functions that the Java looks up, `NRD.dll` needs nothing but Windows' own DLLs, and the structs that Java fills have the same bytes on both systems. Whether the game unpacks and loads them, and whether NRD, FSR, or DLSS then work, is unknown.
- **AMD's DLLs want Microsoft's C++ runtime** (`MSVCP140.dll`, `VCRUNTIME140.dll`), which most machines have from the Visual C++ redistributable; without it they fail to load and the settings name the reason. `NRD.dll` and `nvsdk_ngx.dll` need nothing of the kind.
- **No XeSS**: Intel's upscaler was left out.

## Jars with libraries

- **Not for passing on as they are**: The jars hold NVIDIA's DLSS libraries, AMD's signed DLLs, libraries made from AMD's (fsr4up-vk, fsr4fg-vk), and for Windows Microsoft's C runtime inside `nvsdk_ngx.dll`. Their licences are in the jar under `natives/<system>/licenses`; read them before giving a jar to anyone but yourself.
- **The Linux jar is built against this system**: Its libraries want glibc 2.43 or newer and a recent libstdc++, and name Nix store paths to find them first. On another distribution they fall back to its own, so an older one fails to load them and the settings name the reason.
- **About 80 MB each**, and as much again unpacked in the game's folder. An update of the mod replaces the unpacked files; nothing removes them when the mod goes.
- **x86-64 only**, and nothing for macOS.

## DLSS (experimental, never run)

- **Never run**: Everything was written and built on an AMD GPU under Linux. Only the byte layouts of NGX's structs (checked with clang for both systems), the links of the NGX library for Linux and Windows and their exported functions, and loading the Linux one were checked. Whether NGX initialises, whether a picture comes out, and how it looks are unknown.
- **Guesses about NGX's conventions**, the likeliest wrong first: the sign of the jitter for upscaling (`-Dsunflower.dlssFlipJitter=true` gives the other one); whether frame generation's motion vector scale counts UV, as its header says, or pixels, as its guide says; the flipped y axis of frame generation's matrices; whether NGX takes images in `GENERAL` and motion vectors in RGBA16F; whether barriers over all stages are enough around its commands.
- **Frame generation needs an RTX 40 or newer**; older RTX cards get DLSS upscaling only, and the log says why.
- **NGX's core comes from the driver**: the NGX library looks for `libnvidia-ngx.so.1` with `dlopen`. On NixOS it is in `/run/opengl-driver/lib`, which the dev shell doesn't put on `LD_LIBRARY_PATH`; add it there if the log says that NGX can't be initialised.
- **Its own logs**: NGX writes into `sunflower/ngx`. `__NGX_LOG_LEVEL=2` makes it say more on Linux; NVIDIA's DLSS overlay is turned on with `__NGX_SHOW_INDICATOR=1` on Linux and the registry value `ShowDlssIndicator` (1024 for release libraries) on Windows.
- **The Windows DLL has never been loaded**: `nix/windows/ngx.nix` links `nvsdk_ngx.dll` on Linux, and the jar for Windows carries it with `nvngx_dlss.dll` and `nvngx_dlssg.dll`.
- **Device extensions for everyone**: A device that has NGX's extensions gets them enabled even while DLSS is off.

## Frame Warp (experimental)

- **Costs frames per second**: CPU and GPU no longer work at the same time, as one waits for the other. At 2560×1440 over a forest that is 51 instead of 55 fps (RX 9060 XT), and 43 with a margin of 8 %, which adds 17 % more pixels and 2.8 ms of GPU time. The margin of 4 % adds half as many: by a lake at that size, 27 fps without a margin, 26 with 4 % and 24 with 8 %, and with FSR 4 at half the size and frame generation 65, 63 and 60 traced frames a second. The warp itself takes 0.12 ms. How much sooner a mouse movement reaches the display hasn't been measured.
- **Made-up edges**: Fast turns still show some blurred, guessed picture at the edge that comes into view. With a field of view of 70, the margin of 4 % covers 1.1° sideways and one of 8 % covers 2.1°. With the lead of 60 % and 60 traced frames a second, that works out to a steady turn of about 170° or 330° a second, which hasn't been measured with a mouse. Faster turns, the first frame of one, and lower frame rates show a strip: 2° beyond the margin are 3.4 % of the screen's width. Turning by 5° within a frame makes up 9.5 % of the screen without a margin, 4.8 % with 8 %, and nothing if 3° of them were traced ahead. The wider the field of view, the less a margin covers. The last picture only helps when turning back.
- **The lead is a guess**: It is missing from the first frame of a turn and wrong in the one where the mouse stops, which the warp then has to turn back.
- **The margin is traced even if nothing can turn**, as in third person or with a screen open.
- **Only looking around is faster**: Walking, jumping, and clicking have the delay that they had. Third person, spectated entities, and the cinematic camera aren't turned at all.
- **Finest detail softens a little** while turning, as the picture is filtered once more.

## Memory & Performance

- **Dynamic geometry is rebuilt every frame.** Capture, upload and BLAS builds scale with visible triangles. Each quad uploads six vertices. After 512 distinct textures in a frame, further ones render white.
- **Geometry bandwidth and shader cost.** With 20 zombies and a held torch, indexed dynamic quads reduced uploads from about 420 to 276 KiB per frame. But with both indexed quads and packed terrain materials, the dry G-buffer took 3.03 ms in a native 1440p forest view on a Radeon RX 9060 XT. Restoring triangle lists and separate material buffers brought it back to 2.23 ms. These short tests did not cover large mob farms or isolate the air visibility pass.
- **Screen-sized memory** grows with pixel count and the warp margin. TAA costs 16 bytes per traced pixel. Even on SDR, the exposed picture and scratch image each take 8 bytes per picture pixel. FXAA, hand lighting and HDR output share that scratch image. Frame warp keeps a second exposed picture and a turned FP16 picture at display size. Inactive clouds, air lighting, emissive reservoirs and warp history release their full-size storage. F7 frees frame images and denoiser pools through deferred destruction. Pipelines, constant buffers and the radiance cache can remain resident.
- **Radiance cache memory**: 32 MB at every size and render distance. At 16 chunks a third of its places are taken and 0.5 % of its buckets are full, so about one cell in a thousand finds no place, going by the odds of 9 or more in a bucket. It hasn't been measured at larger distances or in flight, where more of them would stay unknown; `-Psunflower.profile` logs it.
- **GPU cost (unoptimized)**: At 1920×1080 a frame over a forest took about 16–17 ms by day and at night (RX 9060 XT, with the frame warp's margin) while it still had ReSTIR GI, which took 1.4–2.0 ms of that, 3.9 ms of it for the denoisers and 0.2 ms each for TAA and for color grading with FXAA. The light in the air takes about 2.1 ms in a village at night at 2560×1440, where the rays per pixel that came before it took 4 ms. Before the denoisers came, the frame took 12.7 and 11.5 ms: 2.5 ms for the rays of diffuse indirect light and 1.4 ms for the spatial pass of ReSTIR GI (removed since), 0.6 ms for the radiance cache and 0.3 ms for reflections, 1.8 ms for translucent surfaces, 1.5 ms for the G-buffer, 1.2 ms for ReSTIR DI, 0.6 ms each for sun shadows and the volumetrics, 0.5 ms for the composite pass, 0.1 ms for the clouds (0.2 ms with half of the picture full of them, 0.3 ms in their midst), and 0.4 ms for the acceleration structures. The passes that trace rays vary by 20 % and more between runs and even within one, so only compare shaders that take turns within a run. Caves, the Nether, and the End haven't been measured at that size. ReSTIR DI and indirect light run at full resolution; optimizing them comes after the visuals.
- **Water that fills the screen is slow**: `translucency_pass.slang` takes 6–7 ms there at 2560×1440, 0.35 ms of it for light from the radiance cache. It needs all 256 vector registers, mostly while it lights what a reflection shows, which leaves room for 5 waves at a time where most passes have 12 to 16. Pixels without anything translucent take no ray, but still go through those few waves: 0.9 ms at 2764×1556 with no water in sight. Shading what a reflection shows in a pass of its own would save at most 1.2 ms of 3.5 ms over a river at that size (the pass without it: 240 registers, 6 waves), less what the new pass and its 24 bytes per pixel and reflection cost, so it was left as it is.
- **The radiance cache costs the same at every size**: It traces about as many paths at a low traced size as at 2560×1440, which with FSR's Performance preset is 0.15 ms more than a path for every 5×5 pixels would take, of 11 ms.
- **The radiance cache takes back part of what it saves**: `gi_diffuse` gets 1 ms faster over the forest, and another 0.17 ms at 2764×1556 without the shadow ray for cells it didn't know, but finding the light takes 0.46 ms and averaging it 0.13 ms, more than the 0.1 ms it was meant to.
- **CPU cost of the TLAS** still scales with loaded terrain when the camera moves or the scene changes. Stable slots skip the terrain scan. Fixed geometry ranges reserve some unused 64-byte records per instance. Dynamic geometry and the GPU TLAS still rebuild each frame.
- **Light grid in lava lands**: A grid over large lava lakes may take several MB, built anew and uploaded whenever the camera has moved 8 blocks. This hasn't been measured in the Nether.
- **No quality presets**: Every ray count is fixed, apart from the anisotropic filter.

## Edge Cases & Platform Limits

- **`F10` keeps layouts**: A reloaded shader has to have the bindings and push constants of the one it replaces. Any other change needs a restart.
- **Pipelines compiled on first use**: Those of frame generation and of HDR output are compiled by the first frame that needs them, which waits for it. How long that is hasn't been timed.
- **Device reports** check libraries and driver support without creating every vendor context. Only an actual render tests dispatch and presentation. A native failure remains cached until Minecraft restarts. The DLSS SDK number describes the package, which can differ from the driver implementation.
- **Hardware requirement**: Requires a Vulkan 1.4 GPU and driver supporting `hostImageCopy`, `VK_KHR_ray_query`, and `VK_KHR_acceleration_structure`. On Windows, AMD's driver has all of them since Adrenalin 25.11.1.
- **Motion vector gaps**: Particles count as standing still in the world. Translucent surfaces have none of their own: a pixel has the motion of what lies behind the water or glass. Animated textures (water, fire) and moving shadows don't show up in them either.
- **Reprojection view shows texel edges**: It samples the previous frame bilinearly while block textures are sampled with nearest filtering, so thin lines along texel edges are expected under motion. Wide bands or whole surfaces lighting up are not.
- **Untested scenarios**: Portal travel in survival, modded dimensions and biomes, and high-speed movement with view bobbing have not yet been thoroughly validated in-game.
- **Live window resize**: Growing the window at runtime triggers a pre-existing vanilla Vulkan swapchain validation error (`runClientGameTest` launches at the target size instead).
- **Reading validation output**: The layer reports "WRITE_AFTER_READ hazard detected" and the like, without `SYNC-HAZARD` and often without `VUID`. Look for `/ERROR]` lines in the log instead.
- **Sync validation blind spot**: Khronos synchronization validation cannot observe raw buffer-device-address reads inside `terrain.slang`, so vertex buffer lifetime hazards require careful review of vanilla's mesh release timing.
- **CI workflow**: `.github/workflows/build.yml` builds inside the Nix shell for `slangc` and has not yet been verified on GitHub Actions.
