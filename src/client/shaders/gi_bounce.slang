// What the rays for indirect light have in common, whichever way they leave a surface: the light that arrives from
// wherever they end.
module gi_bounce;
import anisotropic;
import clouds;
import color;
import foliage;
import frame;
import hit_material;
import light_candidates;
import lighting;
import lights;
import noise;
import reservoir;
import surface;
import terrain;
import tracing;
import translucent_rays;

static const uint HIT_LIGHT_CANDIDATES = 4;
static const uint HIT_ENTITY_CANDIDATES = 2;
// Brighter samples than this are too rare for the denoiser to average out.
static const float MAX_RADIANCE = 12;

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
// has to do, so the brighter one gets it more often.
float3 directLightAt(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, Surface surface, inout Random random)
{
    HitTarget target = { surface };
    float3 sun = sunlightOn(surface.foliage, surface.normal, length(surface.position)) * cloudShadow(surface.position);
    Selection selection = Selection();
    if (frame.has(Feature::EmissiveLights))
        selection = drawEmitters(target, HIT_LIGHT_CANDIDATES, HIT_ENTITY_CANDIDATES, random);

    float sunImportance = luminance(sun);
    float emitterImportance = selection.weight() * selection.importance;
    float total = sunImportance + emitterImportance;
    if (total <= 0)
        return 0;
    if (random.next() * total < sunImportance)
        return sun * sunShareOn(query, hit, surface) * total / sunImportance;

    Emitter emitter;
    if (!emitterOf(selection.key, emitter))
        return 0;

    float3 point = emitter.samplePoint(selection.point);
    float3 tint = emitterTint(query, surface.rayOrigin(point - surface.position), selection.key, emitter, point);
    return tint * target.lightFrom(emitter, point) * selection.weight() * total / emitterImportance
        * lightGridCoverage(surface.position);
}

// Light that arrives from a direction by way of the surface there. `emission` is how much of its own glow to count if
// it is an emissive block, whose light the ReSTIR passes have already found.
public float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, float spread,
                        float emission, inout Random random)
{
    ShadedHit shaded = ShadedHit(hit, direction, RayFootprint.cone(spread));
    Surface surface = shaded.surface;
    float3 albedo = srgbToLinear(shaded.material.color);
    if (hit.hasFlag(FLAG_UNLIT))
        return albedo;

    // Vanilla's block light stands in for the ReSTIR passes without them. Ores and mobs have neither.
    bool isEmitter = frame.has(Feature::EmissiveLights) ? shaded.glow > 0 : surface.blockLight > 0;
    // Before the shadow ray, whose registers would otherwise also have to hold what this is made from. That many leave
    // room for fewer threads at a time.
    float3 ownLight = shaded.emission() * (isEmitter ? emission : 1);

    // Vanilla's light levels stand in for all further bounces.
    float3 light = directLightAt(query, hit, surface, random)
        + illumination(surface.normal, surface.skyLight, 0)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    return albedo * light + ownLight;
}

// Rays that get below the surface through its vertex normals come out again on top.
public float3 aboveSurface(float3 direction, VisibleSurface surface)
{
    // A plant's normal has nothing to do with its quads, and both sides of them are open.
    if (isPlant(surface.foliage))
        return direction;

    float3 up = surface.geometricNormal * (dot(surface.geometricNormal, surface.normal) >= 0 ? 1 : -1);
    return direction - 2 * min(dot(direction, up), 0) * up;
}

public float3 clampRadiance(float3 radiance)
{
    return radiance * min(1, MAX_RADIANCE / max(luminance(radiance), 1e-4));
}
