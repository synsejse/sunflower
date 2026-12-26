# Current Limitations

What looks wrong, doesn't work, costs a lot or hasn't been tested. [Features](features.md) lists what works and
[Architecture](architecture.md) explains how.

Unless a line says otherwise, measurements come from a Radeon RX 9060 XT with Mesa's RADV on Linux and a Ryzen 5 9600X.
"Traced" is the size at which rays are traced, before upscaling. A PQ step is one of the 1023 steps of brightness of an
HDR10 picture. A commit after a number says that the renderer has changed since.

[Fix priorities](#fix-priorities) · [Verification gaps](#verification-gaps) · [Other mods](#other-mods) ·
[Memory and performance](#memory--performance)

## Fix priorities

**Easy** means a local change, **Moderate** spans several paths or scenes, and **Hard** involves GPU debugging, changes
across the renderer or an external library.

| Impact | Effort | What is left to fix |
| --- | --- | --- |
| Medium | Moderate | [Dimensions without a skybox](#world-geometry-and-atmosphere) look like the Nether. |
| Medium | Moderate | [Guesses about materials and glow](#materials-and-emitters) fail with some resource packs. |
| Medium | Moderate | [HDR highlights](#hdr-output-experimental) may show through outlines. |
| Medium | Moderate | [FSR upscaling](#fsr-4-upscaling) enlarges noise and leaves coarse edges around what vanilla draws. |
| Medium | Hard | [Modded models](#world-geometry-and-atmosphere) can be missing from the traced picture. |
| Medium | Hard | [Thin layers and moving reflections](#motion-and-reprojection) smear or break up. |
| Medium | Hard | [Hands](#hands-and-denoising) get no shadow across a single finger and no sharp reflections. |
| Medium | Hard | [Fast turns](#frame-warp) show guessed edges. |
| Medium | Hard | [GPU memory and frame time](#memory--performance) grow with resolution, plants, water and moving things. |
| Low | Easy | [Bright colors](#weather-and-color) shift in hue. |
| Low | Moderate | FSR 4 [freezes the game once](#fsr-frame-generation) when it is first switched on. |
| Low | Moderate | [Fine details](#anti-aliasing) shimmer, [light in the air and clouds](#fog--volumetrics) lag, and smoke and beams can show a seam every 64,000 blocks. |
| Low | Moderate | [Wind, puddles and foliage shadows](#weather-and-color) disagree about what moves or stays dry. |
| Low | Moderate | [The sky](#world-geometry-and-atmosphere) and [exposure](#weather-and-color) miss differences between places and times of day. Signs and name tags [ignore traced light](#world-geometry-and-atmosphere). |
| Low | Hard | [Lights of entities](#materials-and-emitters) and [stacked translucent layers](#world-geometry-and-atmosphere) are limited in number. |

### Verification gaps

A missing test doesn't mean that something is broken.

| Impact if broken | Effort | What still needs checking |
| --- | --- | --- |
| High | Moderate | [Windows itself](#windows-only-run-in-wine). The jar for it has only run in Wine. |
| High | Moderate | [Distant terrain](#distant-terrain) on servers, and its peak memory while it loads. |
| High | Hard | [DLSS](#dlss-never-run) on an NVIDIA GPU. |
| Medium | Moderate | [FSR 4](#fsr-4-upscaling) and [FSR 3.1](#fsr-31) on other GPUs. |
| Medium | Hard | [HDR](#hdr-output-experimental), [frame pacing](#fsr-frame-generation) and [mouse latency](#frame-warp) on real displays. |

## Missing World Elements

### Distant terrain

Experimental and off by default.

- **Needs a Voxy that you build yourself**. The jars don't include it. It takes the [storage
  companion](development.md#distant-terrain) made from Voxy 0.2.21-beta.
- **Only what you have explored** on servers, as the terrain comes from chunks that the client has received. In
  singleplayer it comes from the whole save, in which places that the world generator hasn't finished stay empty.
- **Gaps** show until Voxy has saved or loaded an area. After entering a dimension or a resource reload, distant
  terrain is missing until it is meshed, nearest first. In a large city with a radius of 256 chunks and a detail of 512
  blocks that takes 7 to 8 s, and 26 s before `81a9851`.
- **Reading the save** takes 7 to 20 s for the 15,000 to 25,000 chunks of three downloaded maps, without a hitch, and
  Voxy's copy then takes 200 to 250 MB on the drive. In chunks that a map editor saved without light, no light crosses
  the borders of the 128 blocks that are lit together.
- **Reach**. It ends at 256 chunks, as far as a ray goes. In the Nether, fog hides everything from 256 blocks on.
- **Simple shapes**. Stairs are whole blocks. Of grass, flowers, torches, fences and chains only the color is left, on
  the ground below. Beyond the detail distance, only every second height of the ground or fewer have it, as voxels keep
  the ground rather than what grows on it. A single fence post or flower then colors its whole voxel, up to 16×16 blocks
  in the far distance. Each side of a block has one texture, so connected textures and flowing
  fluids lose detail. The colors of biomes don't blend into each other. Silhouettes can shift where the size of the
  voxels changes.
- **Memory**. With about 3000×3000 explored blocks of forests and hills and a radius of 128 chunks, the meshes take 298
  MiB of graphics memory at a detail of 256 blocks, 830 MiB at the default of 512 and 1,775 MiB at 1024. The peak while
  loading hasn't been measured.
- **The whole save** fills land that would stay empty, which costs what land costs: in a city at the sea with a radius of
  256 chunks, 1 to 5 ms of GPU time where new land comes into view, and 2.9 to 3.9 GB of graphics memory for the meshes
  instead of 1.7 to 2.7 GB. It can be switched off.
- **Frame time**. In those hills the detail doesn't change the GPU time. In a large city with a radius of 256, a detail
  of 512 instead of 256 blocks costs about 7 % of the frame rate: 40.6 instead of 43.7 fps over the rooftops, at
  2560×1440 with FSR 4 Performance, frame generation and ReSTIR PT (`6159c8f`). In dimensions without sky light, caves
  that nobody can see into are meshed too, which hasn't been timed.
- **Teleports and fast flights** can make the render thread split many tiles in one frame, which can show as a hitch.
  Neither of two measured flights in that city needed it.
- **Untested** on servers and on Windows.

### World geometry and atmosphere

- **What is out of view**. Entities and block entities that vanilla culls cast shadows and show in reflections only
  within 48 blocks of the camera. Their translucent parts never show in a reflection.
- **Modded models**. Sunflower traces what mods submit the way vanilla does. What a mod draws by other means can be
  missing or lie over the picture.
- **Sign text and name tags**. Vanilla draws them over the traced picture, so they get no traced shadows, and glass in
  front of them doesn't tint them.
- **Dimensions without a skybox** go the way of the Nether: its haze that lights surfaces, its storm and its nearby
  border fog, in the fog color of their own biomes.
- **Overworld sky**. Dawn has the colors of dusk in reverse. The sky doesn't change with the height of the camera, and
  mountains cast no shadows onto clouds. Clouds and stars move with the time of day, so they stand still where the game
  rule `advance_time` is off.
- **The void**. The view doesn't darken as the camera falls into it.
- **Translucent layers**. Only the nearest eight along a ray show, which dense smoke or stacked glass can exceed. Layers
  that would reflect less than 2 % of the picture mirror the sky alone.

## Anti-Aliasing

- **A softer picture**. TAA and FXAA soften distant textures. Neither runs on an upscaled picture.
- **Trails**. What the camera uncovers behind terrain, and shadows that move, can trail faintly on rough textures with
  TAA.
- **Tiny lights**. At low traced resolutions a ray can miss a whole flame, which then shimmers. Distant light bokeh only
  widens what the rays have found.
- **Stars** can shimmer near the horizon at low traced resolutions.
- **Water and glass**. Motion of a reflection is worked out for a flat and still mirror. What waves, moving mobs or the
  sky do in it softens in motion.
- **Overlays**. Vanilla's text, outlines and HUD are drawn after TAA and FXAA, which don't smooth them.

## Fog & Volumetrics

- **Light in the air lags**. It is averaged over up to 32 frames for the glow of lamps and 16 for shafts, so a moving
  lamp or shadow takes a moment to settle.
- **Coarse shafts**. A cell of the [air grid](architecture.md#the-grid-of-the-air) covers 8×8 traced pixels, and is
  nearly six blocks deep at its far end 188 blocks away. Thin shafts merge. Narrow beams through leaves soften, and
  shafts flicker at moving silhouettes and at gaps between leaves.
- **Thin things in front of shafts**, such as distant grass, can take the light in the air of what is beside them, as it
  is only found for one of every 2×2 pixels.
- **Reflections leave things out**. They have no shafts, and the End's beams only before the sky, where no island shades
  them. Translucent things in a reflection get no shadows and reflect nothing, and lamps mostly light them by vanilla's
  light levels. What metal in a reflection mirrors has no clouds, water, glass or particles, and metal in water and
  glass looks matte. Bounced light skips translucent surfaces.
- **One medium per view**. Fog is that of whatever the camera is in. Rays that cross the surface of water don't change
  it.
- **Cave fog** depends on the camera's sky light and its depth below sea level. A cave high in a mountain has none, nor
  does a tunnel that is seen from outside.
- **Clouds** average up to 16 samples per pixel, fewer after motion or a change of light, so they can take a moment to
  settle. At low frame rates their finest wisps blur, because these drift more slowly than the rest.
- **Cloud shadows** (off by default) leave out the finest shapes, take at most 70 % of the light, and are gone once the
  sun or moon is about 6° above the horizon.
- **Shafts under a roof**. Shafts get stronger under a canopy, which is told by the height of the highest block. Glass
  and opaque roofs look alike to it.
- **Smoke** loses its fine detail with distance, which keeps it from flickering in flight.
- **Colored light fog** doesn't go around corners. Held lights and lights of entities have none. Dense lava and moving
  shadows haven't been compared with a reference.
- **Every 64,000 blocks**, first at ±32,000, the coordinates that smoke and beams go by start over. They can show a seam
  there.

## Lighting & Shading

### Indirect light and history

- **Fallback to vanilla's light**. Where no light is traced, vanilla's light levels stand in, and all lamps have the
  same warm color.
- **Light ends after its last bounce**. With the default of two bounces, a lantern room is 2 % darker than with eight,
  and an overgrown corridor in Mosslorn 4 %. White rooms that the sun reaches at one spot lose the most brightness and
  color.
- **Bounced light is matte**. Polished gold tints a wall but throws no bright patches onto it. Only reflections follow
  light from mirror to mirror.
- **Missed light changes**. Old light fades quickly only where a pixel had already picked the lamp that has changed, or
  where a lamp is new. A lamp behind a door that opens, or an entity that begins to glow, can take longer to show.
- **Carried lights** change the light around them all the time, which can make it noisier.

### Materials and emitters

- **Materials are told by color**. [Integrated PBR+](features.md#ray-traced-rendering) goes by the block and the colors
  of its texture, so resource packs with other colors can shine or glow in the wrong places. LabPBR maps aren't read,
  and blocks that it doesn't know look matte.
- **Glow is a guess** for light-emitting blocks without a material: their bright texels glow, pale parts that shouldn't
  included.
- **Light on water, glass and smoke** is found at half resolution for one layer per pixel. Edges thinner than two
  traced pixels and layers that another one outshines can take vanilla's light instead, which has other colors near
  colored lamps.
- **Shadows on glass, ice and slime** have hard edges in sunlight, and a held light casts none on them or on water.
- **Reach of lamps**. Blocks light their surroundings within a grid of 256×128×256 blocks around the camera, and fade to
  vanilla's block light over the last 16. The grid follows in steps and is built in the background, so its edge isn't
  always equally far away, and a new lamp lights up a moment after its block appears.
- **Lights of entities**. Up to 31 within 64 blocks count, nearby and strong ones first. Many kinds of entities give
  none unless they burn, glow or hold a lamp.
- **Shadows of what is see-through**. The see-through parts of mobs, particles and flames cast none, not even a tinted
  one.
- **Plants** let some sunlight through, but none of the light of lamps, because rays to lamps would take 0.6 ms longer
  through a field of grass (`0d92460`). Leaves of trees let nothing through their texels.
- **Texture Relief** (off by default). Raised edges go dark once the sun is behind the face of their block. With Smooth
  Texture Relief, slopes that face a lamp are too dark by 0.2 to 0.4 times the light of the flat face, and relief
  between two lamps on opposite sides almost disappears.

### Water

- **Sunlight in water** bends at the surface only for what the camera sees directly. Bounced light, mirror images and
  see-through things under water take it as if it went straight on, and without **Water Waves** so does everything that is
  seen from above. The sides of blocks in water get as much light as in air, though it comes from higher up.
- **Lamps under water** lose light on their way out through the surface. What they light under water is as bright as it
  would be in air.
- **Reflections**. The light on what water and glass mirror has half the resolution and no waves, so the shadow of a
  lamp is softer there than in the picture.
- **White water** is only a surface. It casts no shadow, lets as much light through as clear water does, and throws up
  no spray. The foam where it lands ends after two blocks and doesn't drift with the current.
- **Wakes** run over water of one height, that of what something has moved through last. Water 0.3 blocks higher or
  lower stays still until the first has been calm for two seconds. Only entities within 32 blocks make waves, all waves
  are equally fast, and they only shade the surface, which stays flat.

### Hands and denoising

- **Hands in the world**. Shadows and reflections show the model of the player instead of the hands in view. The light
  of a held item comes from a point half a block from the eye, on the side of its hand, not from the item.
- **Light on hands** is that at the camera and follows with a delay of about 0.15 s. No shadow crosses a single finger,
  and polished items mirror nothing sharply. Under water, hands get its tint but no fog.
- **Lag**. The denoiser averages up to a second. Shadows of lamps can soften, and changes take a moment: 0.6 s after
  glowstone is placed in a dark corridor, the picture is 24 PQ steps off on average (`6f3897d`). What a broken block
  uncovers keeps a trace of old light at its edges for up to half a second.
- **Without NVIDIA's NRD library** light is noisy and sun shadows are sharp. The Linux and Windows jars include it. If
  it doesn't load, **System & Compatibility** shows why.
- **Flicker at edges**. Grass and other edges narrower than a pixel flicker in light that few rays find, such as that of
  lamps in a dark corridor. There, 21 to 32 displayed pixels per frame stand out from their median by more than 20 PQ
  steps while the camera is still (1331×749 traced, FSR 4 Performance, 2560×1440, `6f3897d`), and nearby grass flickers
  more while it moves. Thin foliage can shimmer in front of a bright opening.
- **Blotches while walking**. Each pixel follows one path of light per frame. A second one (**Light Paths**) makes them
  about a fifth weaker but adds 5.0 ms at 1331×749 traced, on average over ten places in Mosslorn (`b24323d`).
- **Edges of lamp shadows**. A pixel can take over a lamp from its neighbour that turns out to be hidden from it, and is
  dark for a frame then. Moving edges can darken or trail. An overgrown corridor is darker by 5 of 251 PQ steps on
  average (`9c2b1d9`).
- **ReSTIR PT** (**Shared Indirect Light**, off by default) adds 1.8 to 2.7 ms at 1331×749 traced, and still pictures
  are neither calmer nor brighter with it. Rough reflections then show no water, glass, particles or clouds.
- **Shadows of foliage**. The shadow of a moving plant still sweeps over the ground, most visibly at a grazing angle.
  Fine leaf patterns blur, and holes that line up in several layers of leaves are missed. How soft a shadow is goes by
  the nearest thing that casts it. Shadows in the air, on translucent surfaces and in reflections aren't smoothed the
  same way.

### Weather and color

- **Wind** moves plants and leaves within 48 blocks, up to 262,144 quads. Lava has no waves.
- **Shadows on waving foliage**. Where light grazes a plant or a vine, its own shadow can come and go with the wind. The
  sides of leaf blocks miss the shadow of whatever is closer than 0.1 blocks.
- **Bending plants**. Plants bend within 32 blocks of the camera. Those in pots, vines, bamboo and stiff ones don't, and
  dropped items and arrows leave all of them alone. Between two mobs a plant can snap from one side to the other.
- **Puddles** ignore entities as shelter and are the same in sun and shade. Whoever comes back from another dimension
  after the rain finds the ground dry. Rings of drops end 24 blocks away, and on water they also show under a glass
  roof. Wet ground costs extra rays until about four minutes after the rain.
- **Rain and snow** don't show in reflections. Generated frames move the streaks along with what is behind them.
- **Eye adaptation** has one exposure for the whole picture, so a dark room and its bright window share it.
- **Lightning**. All shadows of a flash point the same way, also right beside the strike, and only the closest bolt
  casts light. Indirect light barely shows a flash.
- **Nebulae** don't color the clouds in front of them. The aurora does.
- **Bright colors** shift in hue: orange turns yellow and blue turns cyan. **Keep Hues** corrects that but changes the
  whole picture, sunlit leaves included, and is at 0 % by default.

## HDR Output (experimental)

- **Tested without a display**. The `hdr` game test runs on gamescope's headless HDR10 surface:
  `RT_HDR=1 scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation -Psunflower.scenes=hdr`.
  There is no recorded check of scRGB, of HDR on Windows or of moving the window between displays.
- **Paper white and peak brightness** are settings, as Sunflower can't measure the panel. The **HDR Brightness** view
  goes by them too.
- **Highlights through overlays**. What vanilla or a mod draws without writing alpha can let a highlight show through.
  Whether outlines do so needs a look at an HDR display.
- **HDR photos** are for programs that read the chunk `cICP` of a PNG. Others show them gray and dull. ffprobe reads
  them as Rec. 2020 with PQ, and nobody has looked at one on an HDR display yet. Plain screenshots are SDR.
- **Frame generation in HDR** has run with FSR 3.1 and FSR 4. With DLSS it stays off in scRGB, which NVIDIA's guide
  rules out.

## FSR 4 Upscaling

- **GPU support**. Only a Radeon RX 9060 XT has been tested. FSR 4 multiplies by matrices of 16x16 8-bit floats, which
  NVIDIA's driver doesn't offer, so it stays off there. The settings screen says so. Linux also needs
  `VK_EXT_cooperative_matrix_maintenance1`.
- **Tested scenes** are a canal by day, torches at night, rain, caves, water up close, smoke, hands, fast turns, flights
  over a city and headless HDR10.
- **Noise is enlarged too**. The denoisers work on fewer pixels, so grain and lag cover more of the screen. Still
  pictures look softer at lower traced resolutions.
- **Leaves flicker against a bright sky**, also in a frozen world. At 2560×1440 about 1,000 pixels per frame stand out
  from their median by more than 20 PQ steps in Performance mode, against 270 at native resolution (`6f3897d`).
- **Coarse edges around vanilla's drawings**. What vanilla draws on top is hidden by the traced depth, which stays small
  and moves with the jitter.
- **When it is first switched on**, the game stands still for 0.6 s. After that, a new mode or window size takes 1 to 6
  ms.

## FSR Frame Generation

- **When it is first switched on**, the game stands still for 2.7 s while the driver compiles the shaders of FSR 4. It
  keeps them on disk, so this happens once per version of the driver. After that, a new window size takes 4 to 8 ms.
- **Delay**. A traced frame shows half a frame later at 2x, two thirds at 3x and three quarters at 4x. [Frame
  warp](#frame-warp) has the delay between mouse and picture with and without it.
- **Hands, HUD and outlines** keep the position of the traced frame in generated ones. Where their colors are close to
  those of the world, the generator can mix them up. Glowing outlines and full-screen effects can drift the same way.
- **Low frame rates**. Thin vines broke up into dots in a fast flight at 11 traced frames per second. Areas that have
  just come into view have no motion to go by.
- **Pacing on a real display** hasn't been measured, neither with variable refresh rate or VSync nor through resizes and
  switches to full screen. **Match Display Refresh Rate** caps the frame rate, but can't promise when a picture appears.
- **Swapchain images**. If the display's surface allows too few, frame generation stays off and says why.

## FSR 3.1

- **Tested on one GPU**, a Radeon RX 9060 XT, over a canal by day at 2560×1440 with upscaling from 67 %, 59 % and 50 %,
  and in headless tests at 1280×720. Speed and compatibility on other GPUs are unknown.
- **Its frame generation** has the same limits as [that of FSR 4](#fsr-frame-generation).
- **GPUs that run fewer than 32 threads in step**. Two of AMD's shaders add up numbers in shared memory without waiting
  for each other, which GPU-assisted validation reports as data races. The search for changes of scene counts on 32
  threads in step, as Radeon and GeForce have them.

## Windows (only run in Wine)

- **What has run**. In Wine 11.23 on Linux, the Windows jar went through all game tests but `hdr` and `distant_terrain`.
  Windows itself, its window and display handling, its drivers and HDR on it haven't been part of any run.
- **FSR 4 frame generation**. AMD's shaders for it crash Mesa's compiler, so the run in Wine used adjusted ones, as [on
  Linux](../nix/linux/fsr4_spirv.py). They also use `VK_NV_cooperative_matrix2`, and it is unknown whether AMD's driver
  for Windows has that.
- **AMD's DLLs** lack the fixes of our [Linux build of FSR 3.1](../nix/linux/fsr3.nix). Validation reports image formats
  in some of their shaders that don't match. That changed no picture on Mesa.
- **Java**. AMD's DLLs need `MSVCP140.dll`, `VCRUNTIME140.dll` and `VCRUNTIME140_1.dll`. Temurin 25 brings them. Other
  builds of Java haven't been looked at.
- **XeSS** isn't supported, neither on Windows nor on Linux.

## Jars with libraries

- **Redistribution**. Builds that contain the Complementary assets must not be passed on, see the
  [README](../README.md#license). The licences of the libraries are in each jar under `natives/<system>/licenses`.
- **Systems**. Linux and Windows on x86-64. Linux needs glibc 2.28 or newer, which rules out Alpine, and DLSS also needs
  the system's libstdc++. All libraries load on Debian 11 and 13, in a container without a GPU.
- **Disk space**. The Linux jar takes 96 MiB and the Windows jar 106 MiB (built on 26 December 2026). The first start
  unpacks another 219 or 186 MiB into `sunflower/natives`, which stay there when the mod is removed. A library that
  the player replaces there lasts until a jar with another set of libraries is installed.

## DLSS (never run)

Nothing here has run on an NVIDIA GPU. On the Radeon, a stand-in for NVIDIA's library upscaled, took the inputs of Ray
Reconstruction and made up to three pictures between two frames, without validation errors and through 1,300 random
changes of settings, window sizes and places. It was written after NVIDIA's guides and isn't part of this repository. It
shows that the game hands over what the guides ask for, not what DLSS makes of it.

What to check first on an NVIDIA GPU:

- **Jitter**. If still pictures shimmer, `-Dsunflower.dlssFlipJitter=true` reverses its sign.
- **Motion scale of frame generation**. NVIDIA's guide wants pixels and its header a range from -1 to 1. Ours is in
  pixels. Look here if generated pictures move too far or not at all.
- **Matrices, image layouts and synchronization** follow our reading of the guides.
- **Ray Reconstruction**. Its picture and cost are unknown. Fog, clouds and see-through layers are blended over the
  light before it is denoised, so noisy light behind them comes out slightly too dark. Layers and mirrors share one
  motion vector with what is behind them.
- **Frame generation** is asked for separately, so it can be missing where upscaling works. At 3x and 4x only the
  presenting has run, with one picture of FSR in place of all: 138 and 179 pictures per second, on average 1.3 and 2.2
  ms off an even pace.
- **Finding the driver**. NVIDIA's library looks for `libnvidia-ngx.so.1` and `libnvidia-ml.so.1`. If DLSS doesn't start
  on Linux, check whether the loader finds these files. The development shell adds NixOS' `/run/opengl-driver/lib` for
  them.
- **Paths**. On Linux, NVIDIA's library only finds its features in a folder whose path is ASCII.
  `-Dsunflower.natives=<folder>` names another folder than that of the game.
- **Logs** should end up in the game's log and in `sunflower/ngx`.
- **Windows**. It is unverified that the four NVIDIA DLLs of the jar load together there.

An RTX 5080 with driver 621.73 for Linux [reports](https://vulkan.gpuinfo.org/displayreport.php?id=54303) every
extension, feature and format that Sunflower asks for.

## Frame Warp

- **Costs frames**. The CPU waits for the traced picture before it reads the mouse. In a forest at 2560×1440 that lowers
  55 fps to 51. The margin costs as much as so many more pixels: 27 fps without one by a lake, 26 with the default of 4
  % and 24 with 8 % (all before `1babdee`).
- **Measured delay**. From reading the mouse to handing the finished picture to the display, a street in a city takes
  41 ms without the warp and less than 1 ms with it, at 42 to 49 fps. With frame generation at 2x these are 56 and 15 ms
  (`88db0c5`, 2560×1440, FSR 4 Performance, HUD hidden). Movement and clicks take 24 and 38 ms with the warp. What the
  mouse, the compositor and the display add hasn't been measured.
- **Guessed edges**. If a turn shows more than the margin holds, the warp fills in the rest from the last picture and
  from what is next to it. That is most visible as a turn starts, stops or reverses.
- **Only looking around** is brought up to date late. Walking and clicking aren't. It takes first person, a grabbed
  mouse and an active window, and stays off with a screen open, asleep or with the cinematic camera.
- **Softer turns**. The turned picture is resampled, which blurs fine detail a little, most of all near the edges.
- **While it can't run**, in third person or with a screen open, the images keep their margin. Denoising, upscaling and
  post-processing still work on it.

## Photo Mode

- **Only a paused world gets better**. On a server or in a world that is open to others, time goes on. The picture then
  stays as in the game, the lens has no effect, and photos have the size of the window, as they do in the first frame
  after a change.
- **Time and weather** can only be changed in a paused world with the Overworld's sky. No lightning strikes, no drops
  splash, and mobs and plants stay as they were.
- **Lens blur** is missing while the camera moves and builds up over 120 frames.
- **Noise goes slowly**. Behind a corner with many lamps, fine grain is left after 2,000 frames, about 17 s at 1331×749
  traced. Photos with twice as many pixels each way take four times as long.
- **Behind fog and glass** the picture is slightly too dark: by up to 5 of 255 and 0.5 on average in a lantern room with
  glass.
- **Reach**. The camera flies up to half the render distance away, and only the chunks around the player are loaded.
- **Poses** move the player's model and nothing else. Feet can hang over uneven ground, and mobs keep the pose that they
  had.

## Other Mods

- **Sodium and Distant Horizons are refused**. Fabric Loader names them when the game starts. Sodium replaces the chunk
  meshes that Sunflower traces, and Distant Horizons draws its terrain over the picture without light, shadows and fog.
  Mods that need Sodium, such as Iris, don't work either. [Distant terrain](#distant-terrain) comes from Voxy instead.
- **What has run alongside**. About fifty mods for 26.3 from Modrinth, in groups, with the terrain, hand and entity
  scenes unchanged: among them Lithium, FerriteCore, Entity Culling, ImmediatelyFast, More Culling, C2ME, Continuity,
  Entity Texture Features, Entity Model Features, 3D Skin Layers, Not Enough Animations, Physics Mod, JEI, Jade, Xaero's
  maps, Litematica, Flashback and Replay Mod. Their own settings and effects weren't gone through one by one. Essential
  only starts in a normal installation and hasn't been tried.
- **Blocks of mods** have no hand-made material, only that of the wood, rock or metal they sound like. Gems that sound
  like metal look like it, and gray or dull ores don't glow. Raised edges and reflections on them cost 0.3 ms on
  average in 16 places of BetterEnd and Biomes O' Plenty, at 2560×1440 with FSR 4 at Performance. Their lamps shine as
  brightly as their light level says, in the color of their texture, which is a guess: for 45 of vanilla's blocks it is
  13° off the hand-picked color on average. The blocks, items and creatures of thirteen content mods, among them Biomes
  O' Plenty, BetterNether, BetterEnd, Farmer's Delight, Macaw's Furniture and Tech Reborn, look like in vanilla.
- **Plants of mods** are told by their sound and by what they let through. A few with other sounds, such as agaves,
  water lilies and glowworm silk, stay stiff and opaque, and small mushrooms that sound like grass sway.
- **Skies of mods** only show in the End. Rough reflections and the light on the land don't know of them, and mirrored
  stars are blurred. Whatever a mod draws before the terrain there counts as its sky.
- **Dimensions of mods** are as bright as the Overworld at that time. What a mod changes in the color or strength of sky
  light and ambient light doesn't show.
- **Better Clouds** draws nothing, as Sunflower turns vanilla's clouds off and draws its own. It says so in the chat.
- **Mods for dynamic lights** such as LambDynamicLights change nothing near the player, where light is traced, but still
  rebuild chunks when a light moves. The game is better off without them.

## Resource Packs

- **What has been compared with vanilla's picture**: every block with Patrix 32x, Faithful 64x and Default HD 128x,
  forests and caves with packs that change models, such as Better Leaves and Fancy Crops, and the glowing parts of New
  Glowing Ores and RAY's 3D Rails. Shine and glow go by [the colors of the texture](#materials-and-emitters), so
  another pack can still surprise.
- **Packs for sky, light or shaders** such as Dramatic Skys and Fullbright change nothing in the world, as Sunflower
  draws its own sky and light.

## Memory & Performance

### GPU time

The GPU is what limits the frame rate. At 640×360, where it has little to do, flights through a city reach 412 to 490
fps (12 chunks). At normal sizes:

| What | GPU time per frame | Measured at |
| --- | --- | --- |
| Whole frame: lantern room, street by day, overgrown corridor | 14.8, 21.8 and 25.0 ms | 1331×749 traced |
| Whole frame: morning forest of the benchmark | 19.4 ms | 1920×1080 |
| Whole frame: BetterEnd's shadow forest, BetterNether's jungle and upside-down forest | 18, 28 and 33 ms | 2560×1440 with FSR 4 Performance, frame generation and ReSTIR PT |
| Whole frame: vanilla's End, on the main island and next to the exit portal | 9.1 and 10.2 ms | 2560×1440 with FSR 4 Performance, frame generation and ReSTIR PT |
| Whole frame: BetterNether's magma land over a lake of lava | 15.8 ms, against 22.4 ms if lava were lit by lamps | 2560×1440 with FSR 4 Performance, frame generation and ReSTIR PT |
| Indirect light, one path over two bounces | 6.6 ms on average over ten places in Mosslorn, 7.9 ms before slangc went from `-O2` to `-O1` (`2cb701c`). 8.0 against 8.5 ms for the paths of ReSTIR PT | 2560×1440 with FSR 4 Performance |
| Every light bounce | 1.6 to 3.6 ms, and 0.1 to 0.5 ms each for reflections, layers and mirrors | 1331×749 traced |
| Denoising of light and shadows | 3.9 ms | 1996×1124 traced, rain at night (`2167d11`) |
| ReSTIR DI | 1.3 to 2.2 ms | 1331×749 traced |
| Light on water, glass and smoke, denoised | 0.5 to 0.7 ms, more with more of them in view | 1331×749 traced |
| Light on smoke that fills the picture, from 55 campfires | 3.4 ms on top of vanilla's light levels | 2560×1440 with FSR 4 Performance (`3c7a99d`) |
| Smooth Texture Relief | 1.0 ms | 1331×749 traced |
| FSR 4 upscaling | about 1.5 ms | 2560×1440, an early run |
| FSR 4 frame generation | about 2.2 ms per traced frame | 2560×1440, an early run |
| Rain and snow | 0.21 ms, growing with the size of the finished picture | 1332×748 |
| Caustics | 0.21 ms wherever there is a sun, also without water in view | any size |
| Sunlight that bends at the surface of water | 0.3 ms with water in much of the picture, seen from above or below | 1920×1080 traced |
| Clouds, while flying through them | 0.2 to 0.4 ms, against 0.1 ms and less for those overhead | 1331×749 traced |
| Several marches through the clouds that water mirrors | 0.15 to 0.2 ms more than a single one, with water filling the picture | 1996×1124 traced |

Of the scenes measured, those full of plants and vines cost the most, as rays look up a texture at each quad with holes
that they meet. Passes overlap and vary by 20 % and more between runs, so compare shaders within one run. Wide water
with several layers hasn't been timed.

### Memory

- **Total**. In the morning forest at 12 chunks and 1920×1080 (1996×1124 traced), frame images took 500 MiB and
  everything in device-only memory 1,057 MiB. Without frame warp, FXAA, soft shadows, bloom, light in the air, indirect
  light, reflections and light of lamps it was 268 and 460 MiB (`8d1c18a`, before ReSTIR came from RTXDI).
- **High render distances**. Vanilla's vertices and their acceleration structures grow with the area, and distant terrain
  comes on top. In a large city at 2560×1440 with a radius of 256 chunks, the game used 6.5 GB at 12 chunks and a detail
  of 512 blocks, 11 to 12.5 GB at 32 chunks and a detail of 256, and 15.5 to 18.5 GB at 32 chunks and a detail of 1024.
  On a card with 16 GB, the GPU then took 15 to 50 % longer for the same view than with a detail of 256.
- **Reservoirs of ReSTIR** take 80 bytes per traced pixel, and 208 with ReSTIR PT: 76 and 198 MiB at 1331×749.
- **Distant terrain** has [figures of its own](#distant-terrain).

### Dynamic geometry and frame costs

- **Everything that moves** is captured, uploaded and built into acceleration structures again in every frame. Its cost
  grows with the number of entities and particles. Chests and other block entities within 48 blocks count too, even
  behind walls: 1,000 chests take 1.3 ms of the CPU's time (`2be4093`).
- **Crowds of mobs**. 300 zombies in view add 1.5 ms on the render thread and 2.7 ms on the GPU, 300 sheep 2.7 and 1.4
  ms. Villagers are the worst, as they wear four models on top of each other, whose holes every ray looks through: 300
  of them add 7.3 and 8.0 ms. Vanilla's render thread takes 0.9 ms for those zombies and 4.0 ms for the villagers.
  Measured at 2560×1440 with FSR 4 Performance, frame generation and ReSTIR PT (`0ccccfd`).
- **Textures**. A frame holds up to 4096 different ones, fewer if the GPU allows less. Whatever exceeds that is white.
- **The render thread** takes 1.3 to 2.1 ms per frame while the camera stands still in a city, and 3.8 to 4.7 ms in a
  sprint flight through it, with 12 chunks and distant terrain at a radius of 256 (`7ed0be6`). Loaded terrain is 0.77 ms
  of that whenever the camera moves (`35344e9`).
- **Crowds of lamps**. The light grid is built again when a lamp in its reach changes or the camera has moved eight
  blocks. Among BetterNether's glowing plants and lava, 76,000 lamps take 35 ms on a worker and an upload of 25 MiB, up
  to 16 times per second while lava flows into new terrain.
- **Garbage collection**. With Java's G1 collector the longest frames of the flights at 640×360 took 18 and 21 ms, with
  ZGC, which Minecraft's launcher uses, 9 and 7 ms. Arguments of your own that choose G1 bring those hitches back.
- **No presets**. Effects can be turned off one by one and saved as profiles, but there are no quality levels to pick
  from.

## Edge Cases & Platform Limits

### Device loss

**Development builds of Mesa** from 14 December 2026 on can hang the GPU while they build the acceleration structures of
moving geometry. The game then ends with `VK_ERROR_DEVICE_LOST`. Mesa's commit `b2778ccb` took out a barrier in its
builder. A small program that repeats such builds hangs after some hundred to some thousand of them with that commit,
and not within 400,000 on Mesa 26.3.2. Sunflower has no workaround, so use a release of Mesa.

One capture of Stonehill Castle at 2560×1440 ended the same way with validation on and no error before it. That may have
been the same fault. [Development](development.md#lost-devices) says how to find the pass that hung.

### Debug views and shader reload

- **Wireframe** shows the nearest triangle, also where glass and water are clear. Nothing behind it shows, and lines
  fade on triangles too small to tell their edges apart.
- **Reprojection Error** can mark the edges of textures although the motion is right. Only wide areas of error are worth
  a look.
- **`F10`** can't take a shader with other bindings or push constants. That needs a restart.

### Window and pipeline lifetime

- **First use**. The pipelines of the wireframe, of Ray Reconstruction's guides, of the inputs of frame generation and
  of HDR presentation compile when they are first needed. How long the game stops for that hasn't been timed.
- **Errors at startup**. The loading screen doesn't report a pipeline that fails to compile. The error comes up when the
  renderer first uses it. Missing shader files fail right away.

### Device support

- **Requirements**. Vulkan 1.4 and the [ray tracing
  features](../src/client/java/com/synsenetwork/sunflower/client/vulkan/RayTracingFeatures.java), among them ray
  queries, acceleration structures, buffer device addresses, descriptor indexing and host image copies. A recent driver
  alone doesn't guarantee them.
- **Upscalers and frame generators** that the machine can't load stay off until the game restarts. One that fails while
  it works is tried again once its settings or the size of the picture change. Passing the checks of **System &
  Compatibility** doesn't prove that one runs.

### Motion and reprojection

- **One motion per pixel**. It follows the layer that shows most. Faint layers, animated textures and what is behind
  moving water can move differently and smear or break up. Upscaling and frame generation also get the depth of the
  opaque surface behind the layers. In reflections, motion and denoising go by the opaque surface as well.
- **Particles** that weren't there a frame ago take the motion of the camera.

### Validation and test coverage

- **Survival** isn't part of the game tests. A script played through it once, with validation: portals to the Nether and
  the End, death, elytra, a boat, a minecart, a horse, swimming, sleeping and the spyglass.
- **Worlds of mods** were looked at in one picture per biome next to vanilla's: BetterEnd, BetterNether, Biomes O'
  Plenty but for three rare biomes, Heaven, Deep Dark Dimension, The Dreaming Realm and Void Dimension.
- **Synchronization validation** doesn't see what shaders read through buffer addresses, such as vanilla's vertices. A
  changed copy of the mod that filled freed vertices with NaN showed no hole in five scenes. Repeat that after changes
  to how `SectionBlasManager` learns of released meshes.
- **Growing the window in a game test** makes validation report a copy that is larger than the swapchain. It comes from
  Fabric's test library, with and without Sunflower.
- **[CI](../.github/workflows/build.yml)** builds the mod on Linux. It doesn't start Minecraft.
