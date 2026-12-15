// What all passes of a frame share: its uniforms, camera rays, and how the G-buffer encodes a surface.
// Not just "frame", which the uniforms below are called.
module frame_shared;

// FrameUniforms writes this, 400 bytes. Positions and matrices are relative to the camera position, as is the TLAS; the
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
    public float3 sunDirection;
    // 0 without a sun, less than 1 in rain.
    public float sunStrength;
    // sRGB
    public float3 fogColor;
    public uint hasSky;
    public float sunIntensity;
    public float ambientIntensity;
    public float blockLightIntensity;
    public float exposure;
    public uint2 size;
    uint2 sizePadding;
    // The corner of the light grid, see lights.slang. Only valid with emissiveLights, like everything about lights.
    public float3 lightGridOrigin;
    // blockKey of the block at that corner.
    public uint lightGridKey;
    // Whether emissive blocks light surfaces directly. Vanilla's block light does without it.
    public uint emissiveLights;
    public uint diffuseGi;
    public uint specularReflections;
    // Linear roughness of everything, as no material says otherwise yet.
    public float defaultRoughness;
    public float3 heldLightPosition;
    // 0 without a light in the player's hand.
    public float heldLightRange;
    public float3 heldLightRadiance;
    public uint hasReservoirHistory;
};

// SceneBindings binds set 0 for all passes; set 1 is each pass's own.
[[vk::binding(0, 0)]] public ConstantBuffer<Frame> frame;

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

// What the camera ray hit, in the albedo image's alpha (see FrameTargets). Compare with isSky and isLit. Lit surfaces
// lie between the two values according to how much they glow themselves, see litKind.
public static const float KIND_SKY = 0;
static const float KIND_LIT_DARK = 77.0 / 255;
static const float KIND_LIT_GLOWING = 179.0 / 255;
public static const float KIND_UNLIT = 1;

// viewZ where there is no surface: far beyond any geometry.
public static const float SKY_VIEW_Z = -1e6;

public bool isSky(float kind)
{
    return kind < 0.25;
}

public bool isLit(float kind)
{
    return kind > 0.25 && kind < 0.75;
}

// `glow` from 0 to 1, see emittedLight in lights.slang.
public float litKind(float glow)
{
    return lerp(KIND_LIT_DARK, KIND_LIT_GLOWING, glow);
}

public float glowOf(float litKind)
{
    return saturate((litKind - KIND_LIT_DARK) / (KIND_LIT_GLOWING - KIND_LIT_DARK));
}

// Row 0 is the bottom one, as in all of vanilla's targets, so UVs and clip space point the same way.
public float2 pixelUv(uint2 pixel)
{
    return (float2(pixel) + 0.5) / frame.size;
}

// Direction of the camera ray through the middle of a pixel. It starts at frame.eye.
public float3 cameraRay(uint2 pixel)
{
    float4 farPoint = mul(frame.clipToWorld, float4(pixelUv(pixel) * 2 - 1, 0, 1));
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

// The surface that cameraRay `direction` hit at this viewDepth.
public float3 reconstructPosition(float3 direction, float viewZ)
{
    return frame.eye + direction * (-viewZ / dot(direction, frame.cameraForward));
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
