// Traces one shadow ray from a lit surface of the G-buffer to the sun, the moon or the End's light. Water and glass on
// its way tint the light, and clouds may dim it. For soft shadows, each ray goes to another point of the light's disc,
// and FrameDenoisers smooths the result.
module sun_shadow;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.vertex_light_word;
import lighting.sun.sun_visibility;
import lighting.surface_lighting;
import sky.atmosphere;
import translucency.translucent_rays;

[[vk::binding(5, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> sunShadowOutput;
[[vk::binding(6, 1)]] [[vk::image_format("r16f")]] RWTexture2D<float> penumbraOutput;

// SIGMA's words for a pixel whose light nothing blocks, and for one that the light doesn't fall on.
static const float CLEAR_PENUMBRA = 65504;
static const float NO_PENUMBRA = 0;
// SIGMA is steadier with noise that soon repeats.
static const uint NOISE_FRAMES = 8;
// Keeps the rays apart from others with the same noise.
static const uint2 NOISE_OFFSET = uint2(23, 41);
// Wind moves the sides of leaf blocks against each other by less than this, in blocks.
static const float LEAF_SWAY = 0.1;
// It tilts them by less than this. Anything more is no side of a block, but a leaf of its own.
static const float LEAF_TILT = 0.1;
// How far behind such a side light may come from, as a cosine, until all of it counts as light from behind.
static const float LEAF_GRAZING = 0.05;

struct SunLight
{
    // 0 in shadow.
    float3 share;
    // In blocks, how far SIGMA may blur the shadow of whatever is in the way.
    float penumbra;
};

// At noon sunlight grazes two sides of every leaf block. There the wind would decide in every frame if a side is in the
// shadow of the leaves above, and all of it would flash. So the ray starts farther from the side than wind moves it,
// and in front of it or behind as if there was no wind. `noise` makes that change little by little while the sun moves.
float3 sunRayOrigin(VisibleSurface surface, float3 direction, float noise)
{
    float3 side = round(surface.geometricNormal);
    if (surface.foliage != Foliage::Leaves || any(abs(surface.geometricNormal - side) > LEAF_TILT))
        return surface.rayOrigin(direction);

    bool isInFront = dot(frame.lightDirection, side) > -LEAF_GRAZING * noise;
    return surface.position + side * (isInFront ? LEAF_SWAY : -LEAF_SWAY);
}

// Whatever the camera doesn't see of the world still casts a shadow.
SunLight sunLightOn<let medium : Medium>(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.lightStrength <= 0)
        return { 0, NO_PENUMBRA };

    // Foliage takes light from behind too.
    if (decodeFoliage(motionVectorImage[pixel].w) == Foliage::None
        && directCosine(normalRoughnessImage[pixel].xyz) <= 0)
        return { 0, NO_PENUMBRA };

    VisibleSurface surface = loadVisibleSurface(pixel);
    if (surface.shareFrom(frame.lightDirection) <= 0)
        return { 0, NO_PENUMBRA };

    uint noiseFrame = frame.has(Feature::RawLight) ? frame.frameIndex : frame.frameIndex % NOISE_FRAMES;
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, noiseFrame);
    float3 direction = sampleLightDirection(noise);
    // At the horizon of a surface, rays to the lower part of the disc would start below it, where nothing stops them.
    if (dot(direction, surface.geometricNormal) * dot(frame.lightDirection, surface.geometricNormal) <= 0)
        direction = frame.lightDirection;
    float footprint = frame.pixelSpread * length(surface.position - frame.eye);
    RayQuery<RAY_FLAG_NONE> query;
    SunRay ray = sunRay(query, sunRayOrigin(surface, direction, noise.x), direction, medium, footprint);

    // SIGMA_FrontEnd_PackPenumbra
    float penumbra = ray.blockerDistance < MAX_DISTANCE
        ? 0.5 * ray.blockerDistance * frame.sunRadius
        : CLEAR_PENUMBRA;
    return { ray.share, penumbra };
}

// Whether a surface may be in water, which takes more rays to find out. Without water in front of it, or around the
// camera, it isn't.
public bool mayBeInWater(uint2 pixel)
{
    return frame.has(Feature::WaterCaustics)
        && (frame.cameraMedium == Medium::Water || refractionAt(pixel, false).w > 0);
}

// The surface is in air for sure, or, with Medium::Water, may be in water.
public void writeSunShadow<let medium : Medium>(uint2 pixel)
{
    SunLight light = sunLightOn<medium>(pixel);
    sunShadowOutput[pixel] = packSunVisibility(light.share);
    if (frame.sunRadius > 0)
        penumbraOutput[pixel] = light.penumbra;
}
