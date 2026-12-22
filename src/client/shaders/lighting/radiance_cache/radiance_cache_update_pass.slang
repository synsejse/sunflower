// Finds light for the radiance cache, along a path from one pixel of each block of frame.cachePathSpacing in each
// direction: that on what the camera sees, and that on what a ray from there hits. As a path ends in the cache too,
// light gets one bounce farther each frame.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import lighting.emissive.light_grid;
import lighting.indirect.light_path;
import lighting.radiance_cache.radiance_cache;
import lighting.sun.sun_visibility;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> sunShadowImage;

static const uint RANDOM_STREAM = 5;

// The light on what the camera sees that other passes have traced already.
float3 directLightAt(uint2 pixel, VisibleSurface surface)
{
    float3 light = unsampledLight(surface.position, surface.skyLight, surface.blockLight);
    light += sunlightOn(surface.foliage, surface.normal, surface.geometricNormal)
        * tracedSunVisibility(sunShadowImage[pixel]);
    if (frame.has(Feature::EmissiveLights))
        light += emissiveDiffuseImage[pixel].rgb;
    return light;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 block : SV_DispatchThreadID)
{
    // Every pixel of the block gets its turn.
    uint spacing = frame.cachePathSpacing;
    uint2 pixel = block * spacing + uint2(spatiotemporalNoise(block, frame.frameIndex) * spacing);
    if (any(pixel >= frame.size) || !isLit(albedoImage[pixel].a))
        return;

    VisibleSurface surface = loadVisibleSurface(pixel);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, random.next2());
    RayQuery<RAY_FLAG_NONE> query;
    Bounce bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, true, random);
    CachePlace(surface.position, surface.geometricNormal, surface.foliage)
        .add(directLightAt(pixel, surface) + bounce.radiance, random);
}
