// What all passes of a frame share: its uniforms, camera rays, and how the G-buffer encodes a surface.
// Not just "frame", which the uniforms below are called.
module frame_shared;
import waving;

// FrameUniforms writes this, 704 bytes. Positions and matrices are relative to the camera position, as is the TLAS; the
// `prev` ones belong to last frame and are relative to last frame's camera. Without history they equal this frame's.
public struct Frame
{
    public float4x4 worldToClip;
    public float4x4 clipToWorld;
    public float4x4 prevWorldToClip;
    // How far the camera has moved since last frame.
    public float3 cameraDelta;
    // Width of a pixel at distance 1.
    public float pixelSpread;
    // Where camera rays start. View bobbing moves it off the camera position.
    public float3 eye;
    // Whether last frame's images show the same world at the same size.
    public uint hasHistory;
    // The view axis with view bobbing, hurt tilt and nausea in it: depth is linear along it.
    public float3 cameraForward;
    public uint frameIndex;
    public float3 prevEye;
    public uint sunShadows;
    public float3 prevCameraForward;
    // One of DEBUG_*.
    public uint debugView;
    // Atmosphere writes these up to `driftSeconds`. The moon is always opposite the sun.
    public float3 sunDirection;
    // One of DIM_*.
    public uint dimension;
    // To whichever of sun and moon lights the world, or the End's own light.
    public float3 lightDirection;
    // Less than 1 while sun and moon take turns at the horizon, 0 where there is no such light.
    public float lightStrength;
    // Of the Nether's biome, gamma-encoded.
    public float3 netherColor;
    // How much it rains, with a short delay.
    public float rainFactor;
    // The same without.
    public float rainStrength;
    // 0 is full, 4 is new.
    public uint moonPhase;
    // For animations. Starts over every hour.
    public float seconds;
    // The time of day, for what drifts with it. Starts over after 2000, as Atmosphere.DRIFT_PERIOD_TICKS.
    public float driftSeconds;
    public float sunIntensity;
    public float ambientIntensity;
    public float blockLightIntensity;
    public float exposure;
    public uint2 size;
    // Milestone #10: how many times the camera rays sample terrain along the long axis of their footprint, 1 for plain
    // mip levels.
    public uint maxAnisotropy;
    // Milestone #5: whether lights far away are widened, see distant_light_bokeh.slang.
    public uint distantLightBokeh;
    // The corner of the light grid, see lights.slang. Only valid with emissiveLights, like everything about lights.
    public float3 lightGridOrigin;
    // blockKey of the block at that corner.
    public uint lightGridKey;
    // Whether emissive blocks light surfaces directly. Vanilla's block light does without it.
    public uint emissiveLights;
    public uint diffuseGi;
    public uint specularReflections;
    // Linear roughness of everything without MATERIALS_INTEGRATED_PBR.
    public float defaultRoughness;
    public float3 heldLightPosition;
    // 0 without a light in the player's hand.
    public float heldLightRange;
    public float3 heldLightRadiance;
    public uint hasReservoirHistory;
    // Atmosphere writes these up to `lavaFogScale`. Add it to a position for noise that stays where it is in the world.
    // Only y is the real one, see Atmosphere.WORLD_PERIOD.
    public float3 cameraWorldPosition;
    public float renderDistanceBlocks;
    // Vanilla's colors of the sky and the fog, gamma-encoded. The sky's is black outside of the Overworld.
    public float3 vanillaSkyColor;
    // One of MEDIUM_*.
    public uint cameraMedium;
    public float3 vanillaFogColor;
    // How much sky light reaches the camera, from 0 to 1.
    public float cameraSkyLight;
    // Where in the End's sky it flashes.
    public float3 endFlashDirection;
    public float endFlashIntensity;
    // To, or straight away from, the round shadow that makes the moon a crescent.
    public float3 moonCoverDirection;
    // How much the surroundings call for strong lightshafts, see LightshaftSense. In the End, 1 while the dragon fights.
    public float lightshaftSense;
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
    // Vanilla's brightness setting, from 0 to 1.
    public float screenBrightness;
    // How much the player suffers from each effect, from 0 to 1.
    public float blindness;
    public float darkness;
    public float lavaFogStart;
    public float lavaFogScale;
    public float volumetricIntensity;
    public uint fog;
    public uint volumetricLight;
    public uint lightshaftSmoke;
    // Only set with emissiveLights.
    public uint coloredLightFog;
    // --- Milestone #6 ---
    // Both only set in the Overworld.
    public uint clouds;
    // Of the middle of the cloud layer.
    public float cloudAltitude;
    public uint cloudShadows;
    // The time that clouds drift by, see Atmosphere.CLOUD_PERIOD_TICKS.
    public float cloudSeconds;
    // The camera's x and z as the clouds' noise sees them, see Atmosphere.CLOUD_PERIOD.
    public float2 cloudOrigin;
    // --- End of milestone #6 ---
    // --- Milestone #8 ---
    // The time of day that stars, nebulae and aurora drift with. Unlike driftSeconds, different each day for 100 days.
    public float nightSkySeconds;
    // How strong rainbows are. Atmosphere works it out from the weather of the last minutes, the biome and the sun.
    public float rainbow;
    public uint stars;
    public uint nightNebulae;
    public uint aurora;
    // --- End of milestone #8 ---
    // --- Milestone #4 ---
    // MATERIALS_* of all that are on, see hasMaterials.
    uint materials;
    // --- Milestone #3 ---
    public uint waterWaves;
    public uint waterCaustics;
    public uint waterFoam;
    public uint fancyGlass;
    // Pads prevWind to byte 656 (16-byte aligned).
    uint2 waterGlassPadding;
    // --- Milestone #7 ---
    // What moved foliage last frame. This frame's wind is in the vertices already.
    public Wind prevWind;
    // Whether light shines through foliage, see foliage.slang.
    public uint foliageSubsurface;
    // --- Milestone #7 end ---

    public bool hasMaterials(uint feature)
    {
        return (materials & feature) != 0;
    }
};

// --- Milestone #4 ---
// Frame.materials, mirrored in FrameUniforms. MATERIALS_GLOWING_ORES and MATERIALS_RELIEF do nothing without the first.
public static const uint MATERIALS_INTEGRATED_PBR = 1;
public static const uint MATERIALS_GLOWING_ORES = 2;
public static const uint MATERIALS_PUDDLES = 4;
public static const uint MATERIALS_RELIEF = 8;
// ---

// SceneBindings binds set 0 for all passes; set 1 is each pass's own.
[[vk::binding(0, 0)]] public ConstantBuffer<Frame> frame;

// Frame.dimension, mirrored in Atmosphere. Any dimension without a sky counts as the Nether.
public static const uint DIM_OVERWORLD = 0;
public static const uint DIM_NETHER = 1;
public static const uint DIM_END = 2;

// Frame.cameraMedium, mirrored in Atmosphere.
public static const uint MEDIUM_AIR = 0;
public static const uint MEDIUM_WATER = 1;
public static const uint MEDIUM_LAVA = 2;
public static const uint MEDIUM_POWDER_SNOW = 3;

// Frame.debugView, in the order of the DebugView enum.
public static const uint DEBUG_NONE = 0;
public static const uint DEBUG_ALBEDO = 1;
public static const uint DEBUG_NORMALS = 2;
public static const uint DEBUG_VIEW_Z = 3;
public static const uint DEBUG_MOTION_VECTORS = 4;
public static const uint DEBUG_MOTION_REPROJECTION = 5;
public static const uint DEBUG_SUN_SHADOW = 6;
public static const uint DEBUG_RESTIR_DI = 7;
public static const uint DEBUG_DIFFUSE_GI = 8;
public static const uint DEBUG_SPECULAR_GI = 9;
public static const uint DEBUG_VOLUMETRICS = 10;

// What the camera ray hit, in the albedo image's alpha (see FrameTargets). Compare with isSky and isLit.
public static const float KIND_SKY = 0;
public static const float KIND_LIT = 128.0 / 255;
public static const float KIND_UNLIT = 1;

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

// Row 0 is the bottom one, as in all of vanilla's targets, so UVs and clip space point the same way.
public float2 pixelUv(uint2 pixel)
{
    return (float2(pixel) + 0.5) / frame.size;
}

// Direction of the camera ray through the middle of a pixel. It starts at frame.eye.
public float3 cameraRay(uint2 pixel)
{
    float2 uv = pixelUv(pixel);
    // --- Milestone #3 ---
    // Under water, everything sways a little.
    if (frame.cameraMedium == MEDIUM_WATER && frame.waterWaves != 0)
        uv += 0.0007 * sin((uv.x + uv.y) * 25 + frame.seconds * 3);

    float4 farPoint = mul(frame.clipToWorld, float4(uv * 2 - 1, 0, 1));
    return normalize(farPoint.xyz - frame.eye * farPoint.w);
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
float2 toOctahedral(float3 normal)
{
    normal /= abs(normal.x) + abs(normal.y) + abs(normal.z);
    return normal.z >= 0 ? normal.xy : (1 - abs(normal.yx)) * signNotZero(normal.xy);
}

float3 fromOctahedral(float2 oct)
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
