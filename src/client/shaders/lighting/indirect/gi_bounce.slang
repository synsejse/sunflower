// What the rays for indirect light have in common, whichever way they leave a surface: what they find where they end.
module gi_bounce;
import common.color;
import common.frame;
import common.math;
import common.noise;
import foliage.foliage;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.vertex_light_word;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import material.hit_material;
import sky.clouds;
import sky.sky;
import translucency.translucent_rays;

static const uint HIT_LIGHT_CANDIDATES = 4;
static const uint HIT_ENTITY_CANDIDATES = 2;
// Brighter samples than this are too rare for the denoiser to average out.
static const float MAX_RADIANCE = 12;
// Less than it may be, so that light from the radiance cache fades with every bounce.
public static const float MAX_CACHED_ALBEDO = 0.9;

// Width of what a diffuse ray stands for at distance 1. Less than it really is, as blurry textures close the gaps
// between leaves.
public static const float DIFFUSE_SPREAD = 0.1;

public struct Bounce
{
    public float3 radiance;
    public float distance;
};

// A surface that a ray hit, which needs no more than the light that it reflects evenly.
struct HitTarget : ILightTarget
{
    Surface surface;

    property float3 position
    {
        get { return surface.position; }
    }

    property bool takesHeldLight
    {
        get { return true; }
    }

    float3 lightFrom(Emitter emitter, float3 point)
    {
        return emitter.radianceAt(position, point)
            * emitterCosine(surface.foliage, surface.normal, normalize(point - position));
    }

    float importanceOf(Emitter emitter, float3 point)
    {
        return luminance(lightFrom(emitter, point));
    }
};

// Direct light on a point that a ray hit, from the sun (or what takes its place) or one emitter. A single shadow ray
// has to do, so the brighter one gets it more often. `isSunlight` tells which one it was.
float3 directLightAt(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, Surface surface, inout Random random,
                     out bool isSunlight)
{
    HitTarget target = { surface };
    float3 sun = sunlightOn(surface.foliage, surface.normal, length(surface.position)) * cloudShadow(surface.position);
    Selection selection = Selection();
    if (frame.has(Feature::EmissiveLights))
        selection = drawEmitters(target, HIT_LIGHT_CANDIDATES, HIT_ENTITY_CANDIDATES, random);

    float sunImportance = luminance(sun);
    float emitterImportance = selection.weight() * selection.importance;
    float total = sunImportance + emitterImportance;
    isSunlight = total > 0 && random.next() * total < sunImportance;
    if (total <= 0)
        return 0;
    if (isSunlight)
        return sun * sunShareOn(query, hit, surface) * total / sunImportance;

    Emitter emitter;
    if (!emitterOf(selection.key, emitter))
        return 0;

    float3 point = emitter.samplePoint(selection.point);
    float3 tint = emitterTint(query, surface.rayOrigin(point - surface.position), selection.key, emitter, point);
    return tint * target.lightFrom(emitter, point) * selection.weight() * total / emitterImportance
        * lightGridCoverage(surface.position);
}

// A surface that a ray hit, with what it makes of the light on it.
public struct Reflector
{
    public SceneHit hit;
    public Surface surface;
    float3 albedo;
    float3 ownLight;

    // `emission` is how much of its own glow to count if it is an emissive block, whose light the ReSTIR passes have
    // already found.
    public __init(SceneHit hit, float3 direction, float spread, float emission)
    {
        ShadedHit shaded = ShadedHit(hit, direction, RayFootprint.cone(spread));
        this.hit = hit;
        surface = shaded.surface;
        float3 glow = shaded.emission();
        albedo = srgbToLinear(shaded.material.color);
        albedo *= shareBesideGlow(glow, albedo);

        // Vanilla's block light stands in for the ReSTIR passes without them. Ores and mobs have neither.
        bool isEmitter = frame.has(Feature::EmissiveLights) ? shaded.glow > 0 : surface.blockLight > 0;
        // Before any shadow ray, whose registers would otherwise also have to hold what this is made from. That many
        // leave room for fewer threads at a time.
        ownLight = glow * (isEmitter ? emission : 1);
    }

    // What leaves it, always the same if vanilla doesn't light it either.
    public float3 radiance(float3 light)
    {
        return hit.hasFlag(FLAG_UNLIT) ? albedo : albedo * light + ownLight;
    }

    // The same for light from the radiance cache.
    public float3 cachedRadiance(float3 light)
    {
        return min(albedo, MAX_CACHED_ALBEDO) * light + ownLight;
    }

    // Whether the radiance cache has a place for it. What moves would leave its light behind.
    public bool isCacheable()
    {
        return frame.has(Feature::RadianceCache) && !hit.hasFlag(FLAG_DYNAMIC | FLAG_UNLIT);
    }

    public CachedLight cachedLight()
    {
        if (!isCacheable())
            return CachedLight.none();

        return CacheCell(surface.position, surface.geometricNormal, surface.foliage).load();
    }

    // The sun and emitters, with a shadow ray. `sunlight` is the luminance of the sun's part.
    public float3 directLight(inout RayQuery<RAY_FLAG_NONE> query, inout Random random, out float sunlight)
    {
        sunlight = 0;
        if (hit.hasFlag(FLAG_UNLIT))
            return 0;

        bool isSunlight;
        float3 light = directLightAt(query, hit, surface, random, isSunlight);
        if (isSunlight)
            sunlight = luminance(light);
        return light + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    }

    public float3 directLight(inout RayQuery<RAY_FLAG_NONE> query, inout Random random)
    {
        float sunlight;
        return directLight(query, random, sunlight);
    }

    // Vanilla's sky light stands in for all further bounces.
    public float3 vanillaIndirectLight()
    {
        return illumination(surface.normal, surface.skyLight, 0);
    }
};

// Light of the sky along a ray that has hit nothing, from a surface with this much sky light. Without the tint of
// whatever translucent is in front, which skyShare traces.
public float3 skyLightBehind(float3 direction, float skyLight)
{
    return seesSky(skyLight) ? skyLightFrom(direction) * frame.ambientIntensity : 0;
}

// The same with that tint, as windows and deep water color it too.
public float3 skyLightAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight)
{
    if (!seesSky(skyLight))
        return 0;

    return skyLightBehind(direction, skyLight) * skyShare(query, origin, direction);
}

// Rays that get below the surface through its vertex normals come out again on top.
public float3 aboveSurface(float3 direction, float3 normal, float3 geometricNormal, Foliage foliage)
{
    // A plant's normal has nothing to do with its quads, and both sides of them are open.
    if (isPlant(foliage))
        return direction;

    float3 up = geometricNormal * (dot(geometricNormal, normal) >= 0 ? 1 : -1);
    return direction - 2 * min(dot(direction, up), 0) * up;
}

// How likely aboveSurface is to turn a direction of sampleCosine into this one, by solid angle. Also how much light from
// there counts, over pi.
public float diffuseDensity(float3 direction, float3 normal, float3 geometricNormal, Foliage foliage)
{
    float cosLight = dot(normal, direction);
    if (isPlant(foliage))
        return max(cosLight, 0) / PI;

    float cosUp = dot(geometricNormal, normal);
    float height = dot(geometricNormal, direction) * (cosUp >= 0 ? 1 : -1);
    if (height <= 0)
        return 0;

    // From above, and from where it has been turned around.
    float cosTurned = cosLight - 2 * height * abs(cosUp);
    return (max(cosLight, 0) + max(cosTurned, 0)) / PI;
}

// Adds the light of emissive blocks from the ReSTIR DI passes to indirect light, each with the distance that it came
// from in alpha. The denoiser blurs light from nearby less, so a part of the distance to the block keeps its shadows
// sharp. It is at most half, as indirect light needs the blur.
public float4 withEmissiveLight(float4 indirect, float4 emissive)
{
    static const float MAX_EMISSIVE_SHARE = 0.5;
    float emissiveLight = luminance(emissive.rgb);
    float share = min(emissiveLight / max(emissiveLight + luminance(indirect.rgb), 1e-6), MAX_EMISSIVE_SHARE);
    return float4(denoisableLight(indirect.rgb + emissive.rgb), lerp(indirect.a, emissive.a, share));
}

public float3 clampRadiance(float3 radiance)
{
    return radiance * min(1, MAX_RADIANCE / max(luminance(radiance), 1e-4));
}
