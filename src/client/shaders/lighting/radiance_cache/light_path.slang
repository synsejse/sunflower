// Follows light back from a surface by up to two bounces and leaves what it finds in the radiance cache. The last
// bounce relies on what the cache knows already, which is how light gets another bounce farther each frame.
module light_path;
import common.color;
import common.frame;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;

// The light on what a ray hit, reflected back along it. Takes the cache's word for it if it can.
float3 lastLight(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight)
{
    RayFootprint footprint = RayFootprint.cone(direction, DIFFUSE_SPREAD);
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, footprint);
    if (!hit.exists())
        return skyLightAlong(query, origin, direction, skyLight);

    // Its whole material would make no difference to the average of a cell.
    Surface surface = foliageSurface(hit.surface(direction));
    float3 albedo = srgbToLinear(sampleSurface(hit, surface, direction, footprint).rgb * foliageTint(surface));
    if (hit.hasFlag(FLAG_UNLIT))
        return clampRadiance(albedo);

    // What moves has no cell of its own and takes the light of the ground below it.
    CachedLight cached = hit.hasFlag(FLAG_DYNAMIC)
        ? groundLightBelow(surface.position)
        : lightForHit(CachePlace(surface.position, surface.geometricNormal, surface.foliage));
    float3 light = cached.isWarm()
        ? cached.total()
        : illumination(surface.normal, surface.skyLight, surface.blockLight);
    return clampRadiance(throughHaze(min(albedo, MAX_CACHED_ALBEDO) * light, direction, hit.distance));
}

// When several paths leave the same surface just one needs to refresh the cells they reach. All fill empty cells.
public enum LightPath
{
    Refresh,
    Reuse,
};

// Lights what a ray hit and returns what it sends back along the ray.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, inout Random random,
                 LightPath path)
{
    Reflector reflector = Reflector(hit, direction, RayFootprint.cone(direction, DIFFUSE_SPREAD), 0);
    Surface surface = reflector.surface;
    CacheCell cell = CachePlace(surface.position, surface.geometricNormal, surface.foliage).cell();
    CachedLight cached = reflector.isCacheable() ? cell.load() : CachedLight.none();
    if (path == LightPath::Reuse && cached.samples > 0)
        return reflector.cachedRadiance(cached.total());

    // A cold hit still needs fresh light for the surface that sent the ray here.
    uint slot = 0;
    bool reserved = false;
    if (reflector.isCacheable())
        reserved = cell.reserve(cached, slot);
    if (!reserved && cached.isWarm())
        return reflector.cachedRadiance(cached.total());

    float sunlight;
    float3 direct = reflector.directLight(query, random, sunlight);
    if (!reflector.isCacheable())
        return reflector.radiance(direct + reflector.standInIndirectLight());

    float3 next = aboveSurface(sampleCosine(surface.normal, random.next2()), surface.normal,
        surface.geometricNormal, surface.foliage);
    float3 indirect = lastLight(query, surface.rayOrigin(next), next, surface.skyLight) + minLight(surface.skyLight);
    if (reserved)
        cell.add(slot, direct, sunlight, indirect);
    // When the path turns a corner inside a cell, the shadow ray here knows more than the cell average.
    if (cached.isWarm())
        return reflector.cachedRadiance(cached.atHit(direct, hit.distance, cell.size));
    return reflector.cachedRadiance(direct + indirect);
}

// The light that reaches a surface along a ray, whose cell isn't part of this. `skyLight` is the surface's.
public float3 lightAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight,
                         inout Random random, LightPath path = LightPath::Refresh)
{
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, RayFootprint.cone(direction, DIFFUSE_SPREAD));
    float3 light = hit.exists()
        ? throughHaze(lightFrom(query, hit, direction, random, path), direction, hit.distance)
        : skyLightAlong(query, origin, direction, skyLight);
    return clampRadiance(light);
}
