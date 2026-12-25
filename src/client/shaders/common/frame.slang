// What all passes of a frame share: its uniforms, camera rays, and how the G-buffer encodes a surface.
// Not just "frame", which the uniforms below are called.
module frame_shared;
import common.math;

// Settings and circumstances that are either on or off, mirrored in FrameUniforms.Feature.
[Flags]
public enum Feature : uint
{
    // Last frame's images show the same world at the same size.
    History,
    SunShadows,
    DiffuseGi,
    SpecularReflections,
    // Emissive blocks light surfaces directly. Vanilla's block light does without it, and nothing about lights is
    // valid.
    EmissiveLights,
    EntityLights,
    // Lights far away are widened, see distant_light_bokeh.slang.
    DistantLightBokeh,
    Fog,
    VolumetricLight,
    LightshaftSmoke,
    // Only with EmissiveLights.
    ColoredLightFog,
    // Both only in the Overworld.
    Clouds,
    CloudShadows,
    Stars,
    NightNebulae,
    Aurora,
    WaterWaves,
    WaterCaustics,
    WaterFoam,
    FancyGlass,
    // See layer_light_pass.slang.
    TranslucentLight,
    // Light shines through foliage, see foliage.slang.
    FoliageSubsurface,
    IntegratedPbr,
    // These two do nothing without IntegratedPbr.
    GlowingOres,
    TextureRelief,
    RainPuddles,
    SpecialPortals,
    PortalEdgeEffect,
    // Only with TextureRelief and a denoiser for diffuse light, see relief_light.slang.
    SmoothRelief,
    // Only with DiffuseGi. Pixels share indirect light, and what rough surfaces mirror of it.
    RestirPt,
    // The light is shown as the rays have found it: for the photo mode to average, or for Ray Reconstruction to smooth.
    RawLight,
    // Only the first of these, see LongExposure. Frames share nothing, as errors that they have in common would stay.
    LongExposure,
};

// What still holds of last frame, mirrored in FrameUniforms.Kept.
[Flags]
public enum Kept : uint
{
    // air_light_pass.slang's.
    Volumetrics,
    // taa_pass.slang's.
    Picture,
    // camera_clouds_pass.slang's, and the layer hasn't been moved.
    Clouds,
    // light_confidence_pass.slang's.
    LightConfidence,
    // The samples of emissive blocks that restir_di_spatial_pass.slang has kept, and the surfaces they were for.
    DiReservoirs,
    // The same for indirect light, from restir_pt_spatial_pass.hlsl.
    PtReservoirs,
    // The emitters in light_grid.slang.
    LightGrid,
    // The light in the player's hand, or there is none.
    HeldLight,
    // What mods drew of the sky around the camera, see end_mirrors.slang.
    ModSky,
};

// Mirrored in Atmosphere. Any dimension without a sky counts as the Nether.
public enum Dimension : uint
{
    Overworld,
    Nether,
    End,
};

// What the camera is in, mirrored in Atmosphere.
public enum Medium : uint
{
    Air,
    Water,
    Lava,
    PowderSnow,
    // Of a mod, with the fog that it gives vanilla.
    OtherFluid,
};

// In the order of DebugView.java.
public enum DebugView : uint
{
    None,
    Albedo,
    Normals,
    GeometricNormals,
    Wireframe,
    Roughness,
    Material,
    Emission,
    LightLevels,
    ViewZ,
    MotionVectors,
    MotionReprojection,
    SunShadow,
    NoisySunShadow,
    RestirDi,
    DiffuseGi,
    NoisyDiffuse,
    SpecularGi,
    NoisySpecular,
    LightChange,
    Translucent,
    Transmission,
    Refraction,
    Volumetrics,
    Clouds,
    ReconstructionGuides,
};

// FrameUniforms writes this member by member, 704 bytes. Positions and matrices are relative to the camera position, as
// is the TLAS; the `prev` ones belong to last frame and are relative to last frame's camera. Without history they equal
// this frame's.
public struct Frame
{
    public float4x4 worldToClip;
    public float4x4 clipToWorld;
    public float4x4 prevWorldToClip;
    // How far the camera has moved since last frame.
    public float3 cameraDelta;
    // Width of a traced pixel at distance 1.
    public float pixelSpread;
    // Where camera rays start. View bobbing moves it off the camera position.
    public float3 eye;
    public uint frameIndex;
    // The view axis with view bobbing, hurt tilt and nausea in it: depth is linear along it.
    public float3 cameraForward;
    Feature features;
    public float3 prevEye;
    public DebugView debugView;
    public float3 prevCameraForward;
    // Of the images that the frame is traced into.
    public uint2 size;
    public float exposure;
    // Linear roughness of everything without Feature.IntegratedPbr.
    public float defaultRoughness;
    public float sunIntensity;
    public float ambientIntensity;
    public float blockLightIntensity;
    public float volumetricIntensity;

    // The corner of the light grid, see light_grid.slang.
    public float3 lightGridOrigin;
    // blockKey of the block at that corner.
    public uint lightGridKey;
    public float3 heldLightPosition;
    // 0 without a light in the player's hand.
    public float heldLightRange;
    public float3 heldLightRadiance;
    // Of the middle of the cloud layer.
    public float cloudAltitude;

    // Atmosphere writes these up to `cloudLightChange`. The moon is always opposite the sun.
    public float3 sunDirection;
    public Dimension dimension;
    // To whichever of sun and moon lights the world, or the End's own light.
    public float3 lightDirection;
    // Less than 1 while sun and moon take turns at the horizon, 0 where there is no such light.
    public float lightStrength;
    // Of the haze in the Nether and the light in the End, as the biome has them. In the Overworld, what the biome makes
    // of the color of the haze, as a factor. Gamma-encoded.
    public float3 biomeColor;
    // How much it rains, with a short delay.
    public float rainFactor;
    // Add it to a position for noise that stays where it is in the world. Only y is the real one, see
    // Atmosphere.WORLD_PERIOD.
    public float3 cameraWorldPosition;
    // How far the scene reaches, distant terrain included, see DistantTerrain.renderDistanceBlocks.
    public float renderDistanceBlocks;
    // Vanilla's colors of the sky and the fog, gamma-encoded. The sky's is black outside of the Overworld.
    public float3 vanillaSkyColor;
    public Medium cameraMedium;
    public float3 vanillaFogColor;
    // How much sky light reaches the camera, from 0 to 1.
    public float cameraSkyLight;
    // Where in the End's sky it flashes.
    public float3 endFlashDirection;
    public float endFlashIntensity;
    // From the camera to the middle of the last bolt of lightning, and how much is left of its flash, from 0 to 1.
    public float3 lightningOffset;
    public float lightningFlash;
    // To, or straight away from, the round shadow that makes the moon a crescent.
    public float3 moonCoverDirection;
    // How much the surroundings call for strong lightshafts, see LightshaftSense. In the End, 1 while the dragon
    // fights.
    public float lightshaftSense;
    // rainFactor without the delay.
    public float rainStrength;
    // How much of a thunderstorm it is, or how much a wither darkens the world, from 0 to 1.
    public float thunderFactor;
    // How much of lightningFlash reaches the land. While it is more than 0, lightDirection is that of the bolt.
    public float lightningLight;
    // 0 is full, 4 is new.
    public uint moonPhase;
    // For animations. Starts over every hour.
    public float seconds;
    // The time of day, for what drifts with it. Starts over after 2000, as Atmosphere.DRIFT_PERIOD_TICKS.
    public float driftSeconds;
    // Both 0 at the horizon and 1 at noon and midnight.
    public float noonFactor;
    public float nightFactor;
    // How much the sky belongs to the day, and how much the light does. Day and night overlap differently in each.
    public float sunFactor;
    public float sunVisibility;
    // Whether the camera is in a biome where it never rains, in one where it snows, or in one of these.
    public float inDry;
    public float inSnowy;
    public float inPaleGarden;
    public float inSulfurCaves;
    // The inverse of how many blocks away the fog hides everything that the biome has on top of the usual haze. 0 in
    // the Nether.
    public float biomeFogDensity;
    // How wet the ground is where it has rained, from 0 to 1. It halves every 30 seconds after that.
    public float wetness;
    // Atmosphere writes vanilla's lightmap tint times the current effect strength. Only for visible surfaces.
    public float3 nightVision;
    public uint bossFog;
    // Vanilla's brightness setting, from 0 to 1.
    public float screenBrightness;
    // How much the player suffers from each effect, from 0 to 1.
    public float blindness;
    public float darkness;
    // The start and reciprocal span of vanilla's fog in blocks, for lava and boss encounters.
    public float environmentalFogStart;
    public float environmentalFogScale;
    // The time of day that stars, nebulae and aurora drift with. Unlike driftSeconds, different each day for 100 days.
    public float nightSkySeconds;
    // How strong rainbows are. Atmosphere works it out from the weather of the last minutes, the biome and the sun.
    public float rainbow;
    // The time that clouds drift by, see Atmosphere.CLOUD_PERIOD_TICKS.
    public float cloudSeconds;
    // The camera's x and z as the clouds' noise sees them, see Atmosphere.CLOUD_PERIOD.
    public float2 cloudOrigin;
    // How much of cloudSeconds has passed since last frame, anything after someone has set the clock.
    public float cloudSecondsPassed;
    // How much the sun, the sky and the weather have changed the light on clouds since then, about 1 from dry to rainy.
    public float cloudLightChange;

    // How far off their middle the camera rays go through pixels, in UV. Different each frame, for whatever averages
    // the frames to smooth edges, and 0 without that. The matrices and motion vectors know nothing of it.
    public float2 jitter;
    // Of the disc that sun shadow rays go to, at distance 1. 0 for sharp shadows.
    public float sunRadius;
    Kept kept;
    // Of the finished picture. An upscaler makes it larger than `size`, and everything after it works at this size.
    public uint2 pictureSize;
    // Over how many surfaces indirect light is followed back from the ones that the camera sees.
    public uint lightBounces;
    // Traced frames per second, smoothed by FrameUniforms for the denoisers and air_light_pass.slang.
    public float smoothedFps;
    // FrameWarp leaves these pixels on each side untraced while late turns are impossible.
    public uint2 unusedMargin;
    // How many paths look for the diffuse light of each pixel.
    public uint lightPaths;
    // Width of a pixel of the finished picture at distance 1, which textures are filtered for. An upscaler or a long
    // exposure makes that from several frames, and can only show the detail that is in them.
    public float textureSpread;
    // The middle of the waves that things make as they move through water, see wakes.slang. Far below everything
    // without any.
    public float3 wakeCenter;
    // Whether lava cools in places, see ipbr_crafted.slang.
    public uint lavaCrust;
    // The biome's at the camera, sRGB.
    public float3 waterColor;
    // How far the End's light on the land is washed out to grey next to biomeColor, see BiomeAir.endLightGrey.
    public float endLightGrey;

    public uint2 tracedPixel(uint2 pixel)
    {
        return clamp(pixel, unusedMargin, size - unusedMargin - 1);
    }

    // How often something has gone by that repeats, so that it is back where it was when `seconds` starts over.
    public float repetitions(int perHour)
    {
        return seconds / 3600 * perHour;
    }

    // Whether this, or any of these, is on.
    public bool has(Feature anyOf)
    {
        return (uint(features) & uint(anyOf)) != 0;
    }

    public bool has(Kept anyOf)
    {
        return (uint(kept) & uint(anyOf)) != 0;
    }
};

// SceneBindings binds set 0 for all passes; set 1 is each pass's own.
[[vk::binding(0, 0)]] public ConstantBuffer<Frame> frame;

// What the camera ray hit, in the albedo image's alpha (see FrameTargets). Compare with isSky, isLit and reflectsLamps.
public static const float KIND_SKY = 0;
public static const float KIND_LIT = 128.0 / 255;
// It is lit, but only by the sun: it gives off so much light itself that no other shows on it, see shareBesideGlow.
public static const float KIND_GLOWING = 160.0 / 255;
public static const float KIND_UNLIT = 1;

// What moves by itself, in the motion vector image's alpha. Foliage has smaller ones, see encodeFoliage.
public static const float MOTION_PARTICLE = 0.75;
public static const float MOTION_DYNAMIC = 1;

public bool isMoving(float4 motion)
{
    return motion.w >= MOTION_PARTICLE;
}

// viewZ where there is no surface: far beyond any geometry.
public static const float SKY_VIEW_Z = -1e6;

// How many pixels wide and high a texel of the volumetrics image is, Target.VOLUMETRICS. It belongs to the pixel at its
// corner, whose ray and depth it has.
public static const uint VOLUMETRIC_DIVISOR = 2;

public bool isSky(float kind)
{
    return kind < 0.25;
}

public bool isLit(float kind)
{
    return kind > 0.25 && kind < 0.75;
}

// Whether the light of lamps and of other surfaces shows on it.
public bool reflectsLamps(float kind)
{
    return kind > 0.25 && kind < 0.56;
}

// Row 0 is the bottom one, as in all of vanilla's targets, so UVs and clip space point the same way.
public float2 pixelUv(uint2 pixel)
{
    return (float2(pixel) + 0.5) / frame.size;
}

// The same for a pixel of the finished picture.
public float2 pictureUv(uint2 pixel)
{
    return (float2(pixel) + 0.5) / frame.pictureSize;
}

// The traced pixel that a pixel of the finished picture lies in: the same one without an upscaler.
public uint2 tracedPixel(uint2 picturePixel)
{
    return min(picturePixel * frame.size / frame.pictureSize, frame.size - 1);
}

// Whether a place in the picture is part of it. What was there last frame may not be.
public bool isOnScreen(float2 uv)
{
    return all(uv >= 0) && all(uv < 1);
}

// The traced pixel at a place in the picture, or the closest one.
public uint2 pixelAt(float2 uv)
{
    return min(uint2(saturate(uv) * frame.size), frame.size - 1);
}

// A previous UV outside of the image, for what was behind the camera: projecting it would mirror it into view.
static const float2 OFFSCREEN_UV = -1;

public float2 clipUv(float4 clip)
{
    return clip.w > 1e-6 ? clip.xy / clip.w * 0.5 + 0.5 : OFFSCREEN_UV;
}

// Previous minus current UV of what stays in place in the world.
public float2 staticMotion(float3 position)
{
    float2 prevUv = clipUv(mul(frame.prevWorldToClip, float4(position + frame.cameraDelta, 1)));
    return prevUv - clipUv(mul(frame.worldToClip, float4(position, 1)));
}

// Direction from frame.eye to a place in the picture.
public float3 rayThrough(float2 uv)
{
    float4 farPoint = mul(frame.clipToWorld, float4(uv * 2 - 1, 0, 1));
    return normalize(farPoint.xyz - frame.eye * farPoint.w);
}

// Direction of the camera ray through the middle of a pixel, which is not quite what this frame sees there.
public float3 steadyCameraRay(uint2 pixel)
{
    return rayThrough(pixelUv(pixel));
}

// Direction of the camera ray that this frame sends through a pixel. It starts at frame.eye.
public float3 cameraRay(uint2 pixel)
{
    float2 uv = pixelUv(pixel) + frame.jitter;
    // Under water, everything sways a little.
    if (frame.cameraMedium == Medium::Water && frame.has(Feature::WaterWaves))
        uv += 0.0007 * sin((uv.x + uv.y) * 25 + TWO_PI * frame.repetitions(1719));
    return rayThrough(uv);
}

// Linear depth, negative in front of the camera as in a right-handed view space.
public float viewDepth(float3 position)
{
    return -dot(position - frame.eye, frame.cameraForward);
}

public float prevViewDepth(float3 prevPosition)
{
    return -dot(prevPosition - frame.prevEye, frame.prevCameraForward);
}

// How far away the surface is that cameraRay `direction` hit at this viewDepth.
public float rayDistance(float3 direction, float viewZ)
{
    return -viewZ / dot(direction, frame.cameraForward);
}

public float3 reconstructPosition(float3 direction, float viewZ)
{
    return frame.eye + direction * rayDistance(direction, viewZ);
}

float2 signNotZero(float2 value)
{
    return select(value >= 0, 1, -1);
}

// The sphere unfolded to a square from -1 to 1.
public float2 toOctahedral(float3 normal)
{
    normal /= abs(normal.x) + abs(normal.y) + abs(normal.z);
    return normal.z >= 0 ? normal.xy : (1 - abs(normal.yx)) * signNotZero(normal.xy);
}

public float3 fromOctahedral(float2 oct)
{
    float3 normal = float3(oct, 1 - abs(oct.x) - abs(oct.y));
    if (normal.z < 0)
        normal.xy = (1 - abs(normal.yx)) * signNotZero(normal.xy);
    return normalize(normal);
}

// For two unorm8 channels. Maps 0 to a whole step, so that axis-aligned normals stay exact.
public float2 packNormal(float3 normal)
{
    return (toOctahedral(normal) * 127 + 128) / 255;
}

public float3 unpackNormal(float2 packed)
{
    return fromOctahedral((packed * 255 - 128) / 127);
}

// For the lower 24 bits of a word.
public uint packNormal24(float3 normal)
{
    uint2 oct = uint2(round(toOctahedral(normal) * 2047 + 2048));
    return oct.x | oct.y << 12;
}

public float3 unpackNormal24(uint packed)
{
    return fromOctahedral((float2(packed & 0xFFF, packed >> 12 & 0xFFF) - 2048) / 2047);
}
