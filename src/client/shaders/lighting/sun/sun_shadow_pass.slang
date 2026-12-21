// Traces one shadow ray from each lit surface of the G-buffer to the sun, the moon or the End's light. Water and glass on
// its way tint the light, foliage ignores very near self-hits, and clouds may dim it. For soft shadows, each ray goes to
// another point of the light's disc, and FrameDenoisers smooths the result.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.vertex_light_word;
import lighting.sun.sun_visibility;
import lighting.surface_lighting;
import sky.atmosphere;
import sky.clouds;
import translucency.translucent_rays;

[[vk::binding(5, 1)]] Texture2D<float4> foliageSunOffsetImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> sunShadowOutput;
[[vk::binding(7, 1)]] [[vk::image_format("r16f")]] RWTexture2D<float> penumbraOutput;

// SIGMA's words for a pixel whose light nothing blocks, and for one that the light doesn't fall on.
static const float CLEAR_PENUMBRA = 65504;
static const float NO_PENUMBRA = 0;
// SIGMA is steadier with noise that soon repeats.
static const uint NOISE_FRAMES = 8;
// Keeps the rays apart from others with the same noise.
static const uint2 NOISE_OFFSET = uint2(23, 41);

struct SunLight
{
    // 0 in shadow.
    float3 share;
    // In blocks, how far SIGMA may blur the shadow of whatever is in the way.
    float penumbra;
};

// A point on the light's disc.
float3 sampleLightDirection(uint2 pixel)
{
    if (frame.sunRadius <= 0)
        return frame.lightDirection;

    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex % NOISE_FRAMES);
    float2 offset = concentricDisc(noise) * frame.sunRadius;
    return normalize(mul(basisAround(frame.lightDirection), float3(offset, 1)));
}

// Whatever the camera doesn't see of the world still casts a shadow.
SunLight sunLightOn(uint2 pixel)
{
    if (!isLit(albedoImage[pixel].a) || frame.lightStrength <= 0)
        return { 0, NO_PENUMBRA };

    // Foliage takes light from behind too.
    Foliage foliage = decodeFoliage(motionVectorImage[pixel].w);
    if (foliage == Foliage::None && directCosine(normalRoughnessImage[pixel].xyz) <= 0)
        return { 0, NO_PENUMBRA };

    VisibleSurface surface = loadVisibleSurface(pixel);
    if (surface.isTurnedFrom(frame.lightDirection))
        return { 0, NO_PENUMBRA };

    float3 direction = sampleLightDirection(pixel);
    // At the horizon of a surface, rays to the lower part of the disc would start below it, where nothing stops them.
    if (dot(direction, surface.geometricNormal) * dot(frame.lightDirection, surface.geometricNormal) <= 0)
        direction = frame.lightDirection;
    // A soft shadow covers the pixel, through which foliage lets the open share of the light. A sharp one tests alpha.
    float beamWidth = frame.sunRadius > 0 ? frame.pixelSpread * length(surface.position - frame.eye) : 0;
    RayQuery<RAY_FLAG_NONE> query;
    SunRay ray = foliage != Foliage::None
        ? foliageSunRay(query, surface.position + unpackSunOffset(foliageSunOffsetImage[pixel]), direction,
            surface.skyLight, foliageShadowGap(foliage, surface.geometricNormal, surface.skyLight), beamWidth)
        : sunRay(query, surface.rayOrigin(direction), direction, surface.skyLight, beamWidth);

    // SIGMA_FrontEnd_PackPenumbra
    float penumbra = ray.blockerDistance < MAX_DISTANCE
        ? 0.5 * ray.blockerDistance * frame.sunRadius
        : CLEAR_PENUMBRA;
    return { celestialShare(ray.tint) * ray.transmission * cloudShadow(surface.position), penumbra };
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    SunLight light = sunLightOn(pixel);
    sunShadowOutput[pixel] = packSunVisibility(light.penumbra == CLEAR_PENUMBRA, light.share);
    if (frame.sunRadius > 0)
        penumbraOutput[pixel] = light.penumbra;
}
