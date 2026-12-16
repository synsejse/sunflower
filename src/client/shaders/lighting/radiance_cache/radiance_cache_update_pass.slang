// Finds light for the radiance cache, along a path from one of several pixels: from the surface that the camera sees on
// to what a ray from there hits, and a last ray from there. Only that one has to rely on what the cache knows already,
// which is how light gets another bounce farther each frame.
//
// Apart from gi_diffuse_pass.slang, which traces the same first ray for every pixel. Together they would need 144
// vector registers instead of 96, which leaves room for 10 instead of 16 waves at a time.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.emissive.light_grid;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.sun.sun_visibility;
import lighting.surface_lighting;
import material.brdf;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> sunShadowImage;

static const uint RANDOM_STREAM = 5;
// Pixels in each direction for one path, as in ScreenPass.Shader.
static const uint BLOCK_SIZE = 5;
// How many samples a cell on screen should get each frame. Up close it covers far more pixels.
static const float VISIBLE_SAMPLES = 16;

// The light on what a ray hit, reflected back along it. Takes the cache's word for it if it can.
float3 lastLight(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight)
{
    RayFootprint footprint = RayFootprint.cone(DIFFUSE_SPREAD);
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, footprint);
    if (!hit.exists())
        return skyLightAlong(query, origin, direction, skyLight);

    // Its whole material would make no difference to the average of a cell.
    Surface surface = foliageSurface(hit.surface(direction));
    float3 albedo = srgbToLinear(sampleSurface(hit, surface, direction, footprint).rgb * foliageTint(surface));
    if (hit.hasFlag(FLAG_UNLIT))
        return clampRadiance(albedo);

    CachedLight cached = CachedLight.none();
    if (!hit.hasFlag(FLAG_DYNAMIC))
        cached = CacheCell(surface.position, surface.geometricNormal, surface.foliage).load();
    float3 light = cached.isWarm()
        ? cached.total()
        : illumination(surface.normal, surface.skyLight, surface.blockLight);
    return clampRadiance(throughHaze(min(albedo, MAX_CACHED_ALBEDO) * light, direction, hit.distance));
}

// Lights what a ray hit, adds that to its cell and returns what it sends back along the ray.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, inout Random random)
{
    Reflector reflector = Reflector(hit, direction, DIFFUSE_SPREAD, 0);
    Surface surface = reflector.surface;
    float3 direct = reflector.directLight(query, random);
    if (!reflector.isCacheable())
        return reflector.radiance(direct + reflector.vanillaIndirectLight());

    float3 next = aboveSurface(sampleCosine(surface.normal, random.next2()), surface.normal,
        surface.geometricNormal, surface.foliage);
    float3 indirect = lastLight(query, surface.rayOrigin(next), next, surface.skyLight) + minLight(surface.skyLight);
    CacheCell cell = CacheCell(surface.position, surface.geometricNormal, surface.foliage);
    CachedLight cached = cell.load();
    cell.add(cached, direct, indirect);
    return reflector.cachedRadiance(cached.isWarm() ? cached.total() : direct + indirect);
}

// Adds the light on what the camera sees, which other passes have found except for `indirect`.
void addVisible(uint2 pixel, VisibleSurface surface, float3 indirect, inout Random random)
{
    float distance = length(surface.position);
    CacheCell cell = CacheCell(surface.position, surface.geometricNormal, surface.foliage);
    // 1 on dynamic geometry, which the cache has no place for.
    bool isDynamic = motionVectorImage[pixel].w > 0.5;
    if (isDynamic || random.next() * cell.pixels(distance) > VISIBLE_SAMPLES * BLOCK_SIZE * BLOCK_SIZE)
        return;

    float3 direct = sunlightOn(surface.foliage, surface.normal, distance) * tracedSunVisibility(sunShadowImage[pixel])
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    if (frame.has(Feature::EmissiveLights))
        direct += emissiveDiffuseImage[pixel].rgb;
    cell.add(cell.load(), direct, indirect + minLight(surface.skyLight));
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 block : SV_DispatchThreadID)
{
    // Every pixel of the block gets its turn.
    uint2 pixel = block * BLOCK_SIZE + uint2(spatiotemporalNoise(block, frame.frameIndex) * BLOCK_SIZE);
    if (any(pixel >= frame.size) || !isLit(albedoImage[pixel].a))
        return;

    VisibleSurface surface = loadVisibleSurface(pixel);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float3 direction = aboveSurface(
        sampleCosine(surface.normal, random.next2()), surface.normal, surface.geometricNormal, surface.foliage);
    float3 origin = surface.rayOrigin(direction);

    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, RayFootprint.cone(DIFFUSE_SPREAD));
    float3 indirect = hit.exists()
        ? throughHaze(lightFrom(query, hit, direction, random), direction, hit.distance)
        : skyLightAlong(query, origin, direction, surface.skyLight);
    addVisible(pixel, surface, clampRadiance(indirect), random);
}
