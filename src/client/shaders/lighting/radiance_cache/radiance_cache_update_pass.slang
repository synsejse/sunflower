// Finds light for the radiance cache, along a path from one pixel of each block of frame.cachePathSpacing in each
// direction: from the surface that the camera sees on to what a ray from there hits, and a last ray from there. Only
// that one has to rely on what the cache knows already, which is how light gets another bounce farther each frame.
//
// Apart from gi_diffuse_pass.slang, which traces the same first ray for every pixel. Together they would need 144
// vector registers instead of 96, which leaves room for 10 instead of 16 waves at a time.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import lighting.emissive.light_grid;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.light_path;
import lighting.radiance_cache.radiance_cache;
import lighting.sun.sun_visibility;
import lighting.surface_lighting;
import material.brdf;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> sunShadowImage;

static const uint RANDOM_STREAM = 5;

// Adds the light on what the camera sees, which other passes have found except for `indirect`.
void addVisible(uint2 pixel, VisibleSurface surface, float3 indirect, inout Random random)
{
    if (surface.isDynamic)
        return;

    float distance = length(surface.position);
    uint level = levelAt(surface.position);
    CacheCell cell = CacheCell(surface.position, surface.geometricNormal, surface.foliage, level);
    if (!cell.takesSample(surface.position, surface.geometricNormal, random.next()))
        return;

    float3 sunlight =
        sunlightOn(surface.foliage, surface.normal, distance) * tracedSunVisibility(sunShadowImage[pixel]);
    float3 direct = sunlight + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (frame.has(Feature::EmissiveLights))
        direct += emissiveDiffuseImage[pixel].rgb;
    indirect += minLight(surface.skyLight);
    uint slot;
    if (cell.reserve(cell.load(), slot))
        cell.add(slot, direct, luminance(sunlight), indirect);

    // Reflections sample both sides of the boundary while the camera crosses it.
    uint across = levelAcross(surface.position, level);
    if (across != level)
    {
        CacheCell next = CacheCell(surface.position, surface.geometricNormal, surface.foliage, across);
        if (next.reserve(next.load(), slot))
            next.add(slot, direct, luminance(sunlight), indirect);
    }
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
    float3 direction = aboveSurface(
        sampleCosine(surface.normal, random.next2()), surface.normal, surface.geometricNormal, surface.foliage);
    float3 origin = surface.rayOrigin(direction);

    RayQuery<RAY_FLAG_NONE> query;
    float3 indirect = lightAlong(query, origin, direction, surface.skyLight, random);
    addVisible(pixel, surface, indirect, random);
}
