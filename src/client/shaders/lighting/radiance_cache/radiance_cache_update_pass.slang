// Finds light for the radiance cache, along a path from one pixel of each block of frame.cachePathSpacing in each
// direction: that on what the camera sees, and that on what rays from there hit.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import lighting.indirect.light_path;
import lighting.radiance_cache.radiance_cache;
import lighting.shown_light;

// As composite_pass.slang reads both: from the denoisers, if there are any.
[[vk::binding(5, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> sunShadowImage;

static const uint RANDOM_STREAM = 5;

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
    CachePath path = CachePath();
    path.meet(CachePlace(surface.position, surface.geometricNormal, surface.foliage),
        shownLight(surface, diffuseImage[pixel], sunShadowImage[pixel]), 1, random);
    // That has all bounces in it already, so what the path finds next is only for the surfaces from there on.
    if (frame.has(Feature::DiffuseGi))
        path = CachePath();

    float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, random.next2());
    RayQuery<RAY_FLAG_NONE> query;
    followForCache(query, path, surface.rayOrigin(direction), direction, surface.skyLight, random);
}
