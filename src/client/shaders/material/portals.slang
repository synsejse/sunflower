// The inside of portals, ported from Complementary Shaders' netherPortal.glsl and endPortalEffect.glsl. Its colors are
// gamma-encoded and its emission multiplies them in that encoding.
module portals;
import common.color;
import common.frame;
import common.scene_effects;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.surface_lighting;

static const float EDGE_EMISSION = 5;
// Lets edge rays reach the frame's surface in spite of rounding.
static const float EDGE_BIAS = 1e-3;

static const uint SWIRL_LAYERS = 8;
static const float SWIRL_DEPTH = 0.4;
static const float NETHER_EDGE_BLOCKS = 0.0625;
static const float MIN_PORTAL_ALPHA = 0.101;
static const float SPRITE_TOLERANCE = 1e-5;

static const uint STAR_LAYERS = 8;
static const uint STAR_REPEATS = 8;
static const float END_EMISSION = 10;
static const float END_EDGE_BLOCKS = 0.08333;
static const float3 END_EDGE_COLOR = float3(0.18, 0.5, 0.45);
static const float3 STAR_COLORS[STAR_LAYERS] = {
    float3(0.3472479, 0.6559956, 0.7387838) * 1.5,
    float3(0.6010780, 0.7153565, 1.060625),
    float3(0.4221090, 0.8135094, 0.9026056),
    float3(0.3492291, 1.0241201, 1.8612821),
    float3(0.7543085, 0.8238697, 0.6803233),
    float3(0.4144472, 0.5648165, 0.8037),
    float3(0.508905, 0.6719649, 0.9982805),
    float3(0.5361914, 0.4476583, 0.8008522)
};

float bayer2(float2 cell)
{
    cell = 0.5 * floor(cell);
    return frac(1.5 * frac(cell.y) + cell.x);
}

// Always the same for a pixel, so that nothing flickers without temporal antialiasing.
float bayer64(float2 pixel)
{
    float sum = 0;
    float weight = 1;
    for (uint i = 0; i < 6; i++)
    {
        sum += bayer2(pixel * weight) * weight * weight;
        weight *= 0.5;
    }
    return sum;
}

// Whether a block lies this way within `distance`. `local` is the position in the block along the direction.
bool touchesBlock(inout RayQuery<RAY_FLAG_NONE> query, float3 position, float3 axis, float local, float distance)
{
    if (local > 1 - distance)
        return isOccluded(query, position, axis, distance + EDGE_BIAS, MASK_OPAQUE);
    if (local < distance)
        return isOccluded(query, position, -axis, distance + EDGE_BIAS, MASK_OPAQUE);
    return false;
}

// Terrain has no block ids, but only portals use their sprite.
public bool isNetherPortal(SceneHit hit, Surface surface)
{
    if (!frame.has(Feature::SpecialPortals) || hit.hasFlag(FLAG_DYNAMIC))
        return false;

    float2 fromCorner = surface.uv - sceneEffects.netherPortalSprite.xy;
    return all(fromCorner >= -SPRITE_TOLERANCE)
        && all(fromCorner <= sceneEffects.netherPortalSprite.zw + SPRITE_TOLERANCE);
}

public bool isEndPortal(SceneHit hit)
{
    return hit.hasFlag(FLAG_END_PORTAL);
}

// Linear light, and an alpha of 0 where the portal dissolves in front of the camera.
public float4 shadeNetherPortal(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit, Surface surface,
                                float3 direction)
{
    float dither = bayer64(pixel);
    float3 normal = surface.geometricNormal;
    float3 right = cross(float3(0, 1, 0), normal);
    float2 spriteCorner = sceneEffects.netherPortalSprite.xy;
    float2 spriteSize = sceneEffects.netherPortalSprite.zw;
    float2 local = saturate((surface.uv - spriteCorner) / spriteSize);

    // Each layer lies deeper behind the surface than the last.
    float2 interval = float2(dot(direction, right), -direction.y)
        * SWIRL_DEPTH / (max(-dot(direction, normal), 1e-3) * SWIRL_LAYERS);
    float2 coord = local;
    float4 color = 0;
    float emission = 0;
    for (uint i = 0; i < SWIRL_LAYERS; i++)
    {
        float depth = (i + dither) / SWIRL_LAYERS;
        coord += interval * depth;
        float4 texel = textures[BLOCK_ATLAS].SampleLevel(frac(coord) * spriteSize + spriteCorner, 0)
            * pow(1 - depth, 0.1);
        emission = max(emission, texel.r);
        color += texel;
    }
    color /= SWIRL_LAYERS;

    color.rgb *= color.rgb * float3(1.25, 1.0, 0.65);
    color.a = color.a * (2 - color.a) * 0.8;
    emission = clamp(pow(emission, 8) * 120, 0.03, 1.2) * 8;

    color.a *= min(hit.distance - 0.2, 1);
    if (color.a < MIN_PORTAL_ALPHA)
    {
        if (color.a < MIN_PORTAL_ALPHA * dither)
            return 0;
        color.a = MIN_PORTAL_ALPHA;
    }

    float edgeDistance = NETHER_EDGE_BLOCKS * dither;
    if (frame.has(Feature::PortalEdgeEffect)
        && (touchesBlock(query, surface.position, right, local.x, edgeDistance)
            || touchesBlock(query, surface.position, float3(0, -1, 0), local.y, edgeDistance)))
    {
        color = float4(normalize(max(color.rgb, 1e-4)) * float3(1, 1, 0.8), 1);
        emission = EDGE_EMISSION;
    }

    float3 light = gammaToLinear(emission) + directRadiance() * directCosine(surface.normal) * surface.skyLight
        + illumination(surface.normal, surface.skyLight, 0);
    return float4(gammaToLinear(color.rgb) * light, color.a);
}

// Eight layers of stars, each a little deeper, larger and turned further than the last.
float3 starfield(uint slot, float3 position, float3 normal, float dither)
{
    // The plane of the portal, and how far the camera is from it.
    float3 world = frame.cameraWorldPosition;
    float depth = position.z;
    float2 planePosition = position.yx;
    float2 planeCamera = world.yx;
    if (abs(normal.y) > 0.9)
    {
        depth = position.y;
        planePosition = position.xz;
        planeCamera = world.xz;
    }
    else if (abs(normal.x) > 0.9)
    {
        depth = position.x;
        planePosition = position.yz;
        planeCamera = world.yz;
    }
    float distance = max(abs(depth), 1e-3);
    float2 slope = -planePosition / distance * 0.06;

    float3 color = float3(0.421, 0.7, 1.6) * 0.14;
    for (uint repeat = 0; repeat < STAR_REPEATS; repeat++)
    {
        float shift = (repeat + dither) * 0.0625 / STAR_REPEATS;
        for (uint layer = 1; layer <= STAR_LAYERS; layer++)
        {
            float angle = radians((21 - 9.39 * layer) * 0.01 + layer * 0.01);
            float sine, cosine;
            sincos(angle, sine, cosine);

            float2 plane = slope * (distance + layer * 0.5 + shift) - planeCamera * 0.05;
            float speed = pow(16.0 - layer, 2) * 0.004 / 150;
            float wind = frac((frame.seconds + 984) * (layer + 8) * 0.125 * speed);
            float2 coord = float2(cosine * plane.x - sine * plane.y, sine * plane.x + cosine * plane.y + wind);
            if (layer % 4 < 2)
                coord = coord.yx + float2(-wind, wind);

            float3 texel = textures[slot].SampleLevel(frac(coord), 0).rgb;
            float3 star = pow(texel, 0.85) * STAR_COLORS[layer - 1] * 0.9 / (30 + layer);
            color += star * length(star) * (3000.0 / STAR_REPEATS);
        }
    }
    return color * float3(0.09, 0.086, 0.06) * 0.9;
}

// Only where the portal lies flat in its frame. The fountain in the middle of the End goes without.
bool isAtEndPortalEdge(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, float dither)
{
    if (!frame.has(Feature::PortalEdgeEffect) || abs(surface.geometricNormal.y) < 0.9)
        return false;

    float2 fromFountain = abs(surface.position.xz + frame.cameraWorldPosition.xz - 0.5);
    if (frame.dimension == Dimension::End && max(fromFountain.x, fromFountain.y) <= 1)
        return false;

    float2 local = frac(surface.position.xz + sceneEffects.cameraBlockFraction.xz);
    float edgeDistance = END_EDGE_BLOCKS * dither;
    return touchesBlock(query, surface.position, float3(1, 0, 0), local.x, edgeDistance)
        || touchesBlock(query, surface.position, float3(0, 0, 1), local.y, edgeDistance);
}

// Linear light of an End portal or gateway.
public float3 shadeEndPortal(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, SceneHit hit, Surface surface)
{
    if (!frame.has(Feature::SpecialPortals))
        return srgbToLinear(surface.tint.rgb);

    float dither = bayer64(pixel);
    if (isAtEndPortalEdge(query, surface, dither))
        return gammaToLinear(END_EDGE_COLOR * EDGE_EMISSION);

    uint slot = NonUniformResourceIndex(geometryRecords[hit.record].textureIndex);
    return gammaToLinear(starfield(slot, surface.position, surface.geometricNormal, dither) * END_EMISSION);
}
