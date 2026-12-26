package com.synsenetwork.sunflower.client.config;

import com.synsenetwork.sunflower.Sunflower;
import dev.isxander.yacl3.config.v2.api.ConfigClassHandler;
import dev.isxander.yacl3.config.v2.api.ConfigField;
import dev.isxander.yacl3.config.v2.api.SerialEntry;
import dev.isxander.yacl3.config.v2.api.serializer.GsonConfigSerializerBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** Persistent client settings stored at {@code config/sunflower.json5}. */
public final class SunflowerConfig {
    /** Of {@link #anisotropicFilter}. */
    public static final int MAX_ANISOTROPY = 16;
    /** What {@link #anisotropicFilter} can be. */
    public static final List<Integer> ANISOTROPY_LEVELS = List.of(1, 2, 4, 8, MAX_ANISOTROPY);
    /** Of {@link #lightPaths}. */
    public static final int MAX_LIGHT_PATHS = 4;
    /** Of {@link #lightBounces}. */
    public static final int MAX_LIGHT_BOUNCES = 8;
    public static final int MIN_FRAME_MULTIPLIER = 2;
    public static final int MAX_FRAME_MULTIPLIER = 4;
    /** Of {@link #frameWarpOverscan}. */
    public static final int MAX_FRAME_WARP_OVERSCAN = 20;

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("sunflower.json5");
    public static final ConfigClassHandler<SunflowerConfig> HANDLER = ConfigClassHandler
            .createBuilder(SunflowerConfig.class)
            .id(Sunflower.id("config"))
            .serializer(config -> GsonConfigSerializerBuilder.create(config)
                    .setPath(FILE)
                    .setJson5(true)
                    .build())
            .build();

    /**
     * Reads the saved settings. Those with a name that this version doesn't know, such as that of a removed debug view,
     * would be {@code null} and take their defaults instead.
     */
    public static void load() {
        if (!HANDLER.load()) {
            keepBroken();
        }
        for (ConfigField<?> field : HANDLER.fields()) {
            replaceNull(field);
        }
    }

    /** The next save would replace a file that someone made a mistake in with the defaults. */
    private static void keepBroken() {
        Path copy = FILE.resolveSibling(FILE.getFileName() + ".broken");
        try {
            Files.copy(FILE, copy, StandardCopyOption.REPLACE_EXISTING);
            Sunflower.LOGGER.error("{} can't be read and is ignored. A copy of it stays at {}", FILE, copy);
        } catch (IOException failure) {
            Sunflower.LOGGER.error("{} can't be read and is ignored, and can't be copied to {}", FILE, copy, failure);
        }
    }

    private static <T> void replaceNull(ConfigField<T> field) {
        if (field.access().get() == null) {
            Sunflower.LOGGER.warn("sunflower.json5 has an unknown value for {}", field.access().name());
            field.access().set(field.defaultAccess().get());
        }
    }

    @SerialEntry(comment = "Enable Sunflower hardware ray tracing. Also toggled in-game with F7.")
    public boolean enabled = true;

    @SerialEntry(comment = "Trace terrain beyond the render distance from the Voxy database. Experimental.")
    public boolean distantTerrain = false;

    @SerialEntry(comment = "In singleplayer, fill distant terrain with all finished chunks of the save. Otherwise it "
            + "only gets what you explore while it is on.")
    public boolean distantTerrainWholeSave = true;

    @SerialEntry(comment = "How far to trace distant terrain from the camera, in chunks (8 to 256).")
    public int distantTerrainRadius = 64;

    @SerialEntry(comment = "Up to where distant terrain shows single blocks, in blocks (256 to 1024). "
            + "Beyond, they double in size whenever the distance does.")
    public int distantTerrainDetail = 512;

    @SerialEntry(comment = "Display the HDR scene in SDR (false) or HDR10 / scRGB (true, experimental).")
    public boolean hdr = false;

    @SerialEntry(comment = "Save each photo of the photo mode as an HDR10 picture too, on any display.")
    public boolean hdrPhotos = false;

    @SerialEntry(comment = "With HDR, how bright white text, menus and white surfaces in daylight are (80 to "
            + "400 nits).")
    public int paperWhite = 200;

    @SerialEntry(comment = "With HDR, the brightest that the display can show (400 to 4000 nits).")
    public int peakBrightness = 1000;

    @SerialEntry(comment = "Turn each finished frame to where the mouse points by then, for less delay. Costs some "
            + "frames per second, as the next frame isn't prepared in the meantime. Also toggled in-game with F8.")
    public boolean frameWarp = true;

    @SerialEntry(comment = "How much wider and higher than the screen to trace for the frame warp, in percent (0 to "
            + "20). More keeps its edges intact in faster turns, but costs as much as a resolution that much higher.")
    public int frameWarpOverscan = 4;

    @SerialEntry(comment = "How far ahead of the camera to trace while it turns, for the frame warp (0.0 for not at "
            + "all, to 1.0 for as far as it will probably get).")
    public float frameWarpRenderAhead = 0.6f;

    @SerialEntry(comment = "Tint what the frame warp fills in at the edges: cyan from the last frame, magenta made up.")
    public boolean frameWarpDebug = false;

    @SerialEntry(comment = "Trace shadow rays toward the sun, the moon, or the End's light.")
    public boolean sunShadows = true;

    @SerialEntry(comment = "Let shadows of the sun, the moon, and the End's light get softer with the distance from "
            + "what casts them. Needs sunShadows and NVIDIA's denoiser.")
    public boolean softSunShadows = true;

    @SerialEntry(comment = "How large the sun is for that, in degrees (0.5 as the real one, to 5.0 for very soft "
            + "shadows).")
    public float sunDiameter = 1.5f;

    @SerialEntry(comment = "Trace light that other surfaces and the sky cast on each surface.")
    public boolean diffuseGi = true;

    @SerialEntry(comment = "How many paths look for that light at each pixel (1 to 4). More make it calmer, and each "
            + "takes as long as the first. With restirPt it is always one.")
    public int lightPaths = 1;

    @SerialEntry(comment = "Over how many surfaces to follow that light, back from the one that it falls on (1 to 8). "
            + "More light up places that the sun and lamps only reach around corners, and take longer.")
    public int lightBounces = 2;

    @SerialEntry(comment = "Share the paths of indirect light, and of the reflections of rough surfaces, between "
            + "pixels and frames before they are smoothed (NVIDIA's ReSTIR PT). Takes longer. Needs diffuseGi.")
    public boolean restirPt = false;

    @SerialEntry(comment = "Smooth indirect light and the light of emissive blocks with NVIDIA's denoiser.")
    public boolean denoiseDiffuse = true;

    @SerialEntry(comment = "Smooth reflections and the highlights of emissive blocks with NVIDIA's denoiser.")
    public boolean denoiseSpecular = true;

    @SerialEntry(comment = "Trace reflections.")
    public boolean specularReflections = true;

    @SerialEntry(comment = "Let every light-emitting block light its surroundings and cast shadows. Without it, "
            + "vanilla's block light does.")
    public boolean emissiveLights = true;

    @SerialEntry(comment = "Use block, mob and item textures to determine shine, reflections and glow.")
    public boolean integratedPbr = true;

    @SerialEntry(comment = "Let ores, amethyst and glow lichen glow. Needs integratedPbr.")
    public boolean glowingOres = true;

    @SerialEntry(comment = "Let a darker crust drift over lava. Needs integratedPbr.")
    public boolean lavaCrust = true;

    @SerialEntry(comment = "Let puddles form under the open sky while it rains, and drops leave rings on them and on "
            + "water. Rings on water need waterWaves.")
    public boolean rainPuddles = true;

    @SerialEntry(comment = "Shade block textures as if their bright parts stood out. Needs integratedPbr.")
    public boolean textureRelief = false;

    @SerialEntry(comment = "Shade raised edges after the light has been smoothed, so that they don't flicker. Needs "
            + "textureRelief and denoiseDiffuse.")
    public boolean smoothRelief = true;

    @SerialEntry(comment = "Roughness of all surfaces without integratedPbr (0.05 for polished, to 1.0 for matte).")
    public float defaultRoughness = 0.85f;

    @SerialEntry(comment = "Direct sunlight and moonlight brightness multiplier (0.2 to 2.5).")
    public float sunIntensity = 1.0f;

    @SerialEntry(comment = "Sky and ambient fill brightness multiplier (0.0 to 2.5).")
    public float ambientIntensity = 1.0f;

    @SerialEntry(comment = "Block light (torches, lanterns, glowstone) brightness multiplier (0.0 to 2.5).")
    public float blockLightIntensity = 1.0f;

    @SerialEntry(comment = "Filmic tonemapping exposure multiplier (0.25 to 2.5).")
    public float exposure = 1.0f;

    @SerialEntry(comment = "Let the exposure follow the brightness of the picture, as eyes get used to light and dark.")
    public boolean eyeAdaptation = true;

    @SerialEntry(comment = "How far it does so (0.0 for not at all, to 1.0 for as far as it can). Night and caves stay "
            + "darker than day.")
    public float eyeAdaptationStrength = 0.6f;

    @SerialEntry(comment = "Let distant terrain fade into haze, caves into darkness, and the world's edge into the "
            + "sky.")
    public boolean fog = true;

    @SerialEntry(comment = "Show the rays of sun and moon in the air, the Nether's storm, and the End's beams.")
    public boolean volumetricLight = true;

    @SerialEntry(comment = "Let smoke drift through the rays of sun and moon.")
    public boolean lightshaftSmoke = true;

    @SerialEntry(comment = "Let light-emitting blocks glow in the air around them. Needs emissiveLights.")
    public boolean coloredLightFog = true;

    @SerialEntry(comment = "Average volumetric light and colored light fog over time, which takes away their grain.")
    public boolean denoiseVolumetrics = true;

    @SerialEntry(comment = "Brightness multiplier for everything that glows in the air (0.0 to 2.0).")
    public float volumetricIntensity = 1.0f;

    @SerialEntry(comment = "Show volumetric clouds in the Overworld's sky and in reflections of it.")
    public boolean clouds = true;

    @SerialEntry(comment = "Height of the middle of the clouds in blocks (-96 to 800).")
    public int cloudAltitude = 192;

    @SerialEntry(comment = "Dim the light of sun and moon on the ground with drifting cloud shadows. Needs clouds.")
    public boolean cloudShadows = false;

    @SerialEntry(comment = "Show stars in the Overworld's night sky.")
    public boolean stars = true;

    @SerialEntry(comment = "Show nebulae in the Overworld's night sky, different ones each night.")
    public boolean nightNebulae = true;

    @SerialEntry(comment = "Show aurora borealis in snowy biomes at full moon.")
    public boolean aurora = true;

    @SerialEntry(comment = "Show the sky that mods like BetterEnd draw in the End in place of Sunflower's own.")
    public boolean modSkies = true;

    @SerialEntry(comment = "Show rainbows after rain while the sun is low.")
    public boolean rainbows = true;

    @SerialEntry(comment = "Show falling rain and snow.")
    public boolean weatherEffects = true;

    @SerialEntry(comment = "Darken the sky and the land in thunderstorms, and let lightning light up both.")
    public boolean thunderstorms = true;

    @SerialEntry(comment = "How many times to sample terrain textures that are seen at an angle (1 for plain mip "
            + "levels, 2, 4, 8 or 16).")
    public int anisotropicFilter = 4;

    @SerialEntry(comment = "Look of the outline around the targeted block (OFF, DEFAULT, RAINBOW, CUSTOM_COLOR, "
            + "VERSATILE).")
    public SelectionOutlineStyle selectionOutline = SelectionOutlineStyle.DEFAULT;

    @SerialEntry(comment = "Color of the outline with CUSTOM_COLOR.")
    public Color selectionOutlineColor = new Color(197, 51, 255);

    @SerialEntry(comment = "Brightness multiplier for the outline with RAINBOW, CUSTOM_COLOR or VERSATILE (0.0 "
            + "to 5.0).")
    public float selectionOutlineBrightness = 1.0f;

    @SerialEntry(comment = "Smooth edges and keep fine detail from shimmering by averaging frames over time (TAA). "
            + "Softens the picture a little.")
    public boolean taa = true;

    @SerialEntry(comment = "Smooth the edges that are left in each finished frame (FXAA). An upscaler does that "
            + "itself, so it has no effect with upscaling.")
    public boolean fxaa = true;

    @SerialEntry(comment = "Trace fewer pixels and let an upscaler make the picture from them, in place "
            + "of TAA and FXAA (OFF, NATIVE for the full size, QUALITY, BALANCED, PERFORMANCE, ULTRA_PERFORMANCE).")
    public UpscalingMode upscaling = UpscalingMode.OFF;

    @SerialEntry(comment = "Whose upscaler that is (FSR_4, FSR_3, DLSS, DLSS_RAY_RECONSTRUCTION). Each needs a GPU "
            + "that runs it and its library, which the mod's jar for your system brings along, and upscaling stays "
            + "off without either. FSR_3 runs on any GPU. DLSS at NATIVE is DLAA. DLSS_RAY_RECONSTRUCTION smooths the "
            + "light too, in place of denoiseDiffuse, denoiseSpecular and what softens shadows.")
    public UpscalerKind upscaler = UpscalerKind.FSR_4;

    @SerialEntry(comment = "Show generated pictures between every two traced frames, which multiplies the "
            + "frames on screen and delays each traced one by half a frame or more.")
    public boolean frameGeneration = false;

    @SerialEntry(comment = "How many frames the display gets for each traced one (2 to 4). More than 2 is DLSS Multi "
            + "Frame Generation, which needs an NVIDIA RTX 50. Everything else stays at 2.")
    public int frameMultiplier = MIN_FRAME_MULTIPLIER;

    @SerialEntry(comment = "Cap traced FPS while generating frames so that all of them together match the display "
            + "refresh rate. A lower Minecraft limit still applies.")
    public boolean limitGeneratedFrames = false;

    @SerialEntry(comment = "Whose frame generation that is (FSR_4, FSR_3, DLSS), under the same conditions as "
            + "the upscaler. DLSS needs an NVIDIA RTX 40 or newer.")
    public FrameGeneratorKind frameGenerator = FrameGeneratorKind.FSR_4;

    @SerialEntry(comment = "Let bright things glow softly on screen.")
    public boolean bloom = true;

    @SerialEntry(comment = "How much of the picture is that glow (0.0 to 0.32).")
    public float bloomStrength = 0.12f;

    @SerialEntry(comment = "Let distant lights glow more at night, in rain, in caves, under water and in the Nether. "
            + "Needs bloom.")
    public boolean bloomFog = true;

    @SerialEntry(comment = "Keep distant lights bright by widening them.")
    public boolean distantLightBokeh = true;

    @SerialEntry(comment = "Color saturation (0.0 to 2.0).")
    public float saturation = 1.20f;

    @SerialEntry(comment = "How much of its own hue a bright color keeps (0.0 to 1.0). At 0, orange turns yellow, red "
            + "orange, and blue cyan as it gets brighter.")
    public float hueKeeping = 0;

    @SerialEntry(comment = "Darken the corners while preserving highlights. Replaces vanilla's vignette.")
    public boolean vignette = true;

    @SerialEntry(comment = "Sharpen the picture a little.")
    public boolean sharpening = true;

    @SerialEntry(comment = "Show moving depths inside of Nether portals, End portals, and End gateways.")
    public boolean specialPortals = true;

    @SerialEntry(comment = "Let portals glow where they meet their frame. Needs specialPortals.")
    public boolean portalEdgeEffect = true;

    @SerialEntry(comment = "Let burning and glowing entities, dropped or carried light sources, and explosions light "
            + "their surroundings and cast shadows. Needs emissiveLights.")
    public boolean entityDynamicLights = true;

    @SerialEntry(comment = "Trace the player's own hands and what they hold like everything else, so that they get the "
            + "light and shadows of where the player is, and glow. Without it, vanilla draws them on top.")
    public boolean tracedHands = true;

    @SerialEntry(comment = "Open the photo mode with the screenshot key (F2): time stops, the camera flies freely, and "
            + "the picture gets better the longer it stays the same. Ctrl+F2 still saves a plain screenshot.")
    public boolean photoMode = true;

    @SerialEntry(comment = "Let waves move over water, which bend what is reflected and what is seen through it.")
    public boolean waterWaves = true;

    @SerialEntry(comment = "Let boats, swimmers and everything else make waves as they move through water. Needs "
            + "waterWaves.")
    public boolean waterWakes = true;

    @SerialEntry(comment = "Let the surface of water bend the light of sun and moon, and waves bundle it on what is "
            + "under water. Needs sunShadows.")
    public boolean waterCaustics = true;

    @SerialEntry(comment = "Show foam where water meets the shore and lands after a fall, and let waterfalls turn "
            + "white on their way down.")
    public boolean waterFoam = true;

    @SerialEntry(comment = "Let clear glass shine, and leave out the frames between blocks of the same glass.")
    public boolean fancyGlass = true;

    @SerialEntry(comment = "Let lamps and the light of other surfaces fall on water, glass, ice, slime, honey and "
            + "smoke, and on what they reflect, instead of vanilla's light.")
    public boolean translucentLight = true;

    @SerialEntry(comment = "Let light shine through grass, flowers, crops, vines and leaves.")
    public boolean foliageSubsurface = true;

    @SerialEntry(comment = "Let grass, flowers, crops and the Nether's vines near the camera wave in the wind.")
    public boolean wavingFoliage = true;

    @SerialEntry(comment = "Let leaves and vines near the camera wave in the wind.")
    public boolean wavingLeaves = true;

    @SerialEntry(comment = "Let grass, flowers and crops near the camera bend aside for players, mobs, boats and "
            + "minecarts that move through them.")
    public boolean bendingPlants = true;

    @SerialEntry(comment = "Maximum chunk radius for compiling off-screen shadow casters (0 to 32; clamped "
            + "to render distance).")
    public int offscreenChunkRadius = 16;

    @SerialEntry(comment = "Maximum new terrain section BLAS builds per frame (8 to 256).")
    public int blasBuildsPerFrame = 64;

    @SerialEntry(comment = "Show active rendering and presentation settings under System Specs in F3.")
    public boolean debugOverview = true;

    @SerialEntry(comment = "Show GPU timings under System Specs in F3. They are measured all the time, so that F3 "
            + "has them the moment it opens.")
    public boolean debugPerformance = true;

    @SerialEntry(comment = "Show detailed scene memory in F3.")
    public boolean debugMemory = true;

    @SerialEntry(comment = "Show one of the renderer's internal images instead of the finished frame (NONE, ALBEDO, "
            + "NORMALS, GEOMETRIC_NORMALS, WIREFRAME, ROUGHNESS, MATERIAL, EMISSION, LIGHT_LEVELS, VIEW_Z, "
            + "MOTION_VECTORS, MOTION_REPROJECTION, SUN_SHADOW, NOISY_SUN_SHADOW, RESTIR_DI, DIFFUSE_GI, "
            + "NOISY_DIFFUSE, SPECULAR_GI, NOISY_SPECULAR, LIGHT_CHANGE, TRANSLUCENT, TRANSMISSION, "
            + "REFRACTION, VOLUMETRICS, CLOUDS, HDR_BRIGHTNESS, RECONSTRUCTION_GUIDES).")
    public DebugView debugView = DebugView.NONE;
}
