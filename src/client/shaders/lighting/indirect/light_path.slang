// Follows light back from a surface, as any path tracer does: to what a ray hits, to the sun or a lamp from there, and
// on along another ray, over frame.lightBounces surfaces.
module light_path;
import common.color;
import common.frame;
import common.math;
import common.noise;
import common.visible_surface;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.surface_lighting;
import material.brdf;
import material.hit_material;
import sky.clouds;
import sky.sky;
import translucency.translucent_rays;

// Surfaces in a reflection count as matte if what they mirror is less than this share of what they reflect.
static const float MIN_MIRROR_CHANCE = 0.1;
static const uint LAMP_CANDIDATES = 4;
static const uint ENTITY_CANDIDATES = 2;
// Brighter samples than this are too rare for the denoiser to average out.
static const float MAX_RADIANCE = 12;
// Less than it may be, so that light in a closed white room fades with every bounce.
static const float MAX_ALBEDO = 0.9;
// Width of what a diffuse ray stands for at distance 1. Less than it really is, as blurry textures close the gaps
// between leaves.
public static const float DIFFUSE_SPREAD = 0.1;
// Sets the first ray of indirect light apart from that of gi_specular_pass.slang and from the sun's, which use the same
// noise.
public static const uint2 INDIRECT_NOISE_OFFSET = uint2(19, 47);

public struct Bounce
{
    public float3 radiance;
    public float distance;
};

// The sun or a lamp that a surface has picked, and the ray that tells whether anything is in the way. Paths find out
// where they go next before they trace it: keeping the surface around for that would take registers, and with them
// some of the threads that a GPU runs at once.
public struct PickedLight
{
    // Light over pi that no ray is needed for.
    public float3 unsampled = 0;
    // That of what has been picked, over the probability of that.
    public float3 radiance = 0;
    float3 origin = 0;
    float3 direction = 0;
    float distance = 0;
    uint mask = 0;

    // The part of its radiance that gets through.
    public float3 share(inout RayQuery<RAY_FLAG_NONE> query)
    {
        return lightShare(query, origin, direction, distance, mask);
    }
};

// A surface that a path has hit. Only reflections of it show what it mirrors. All other paths take it as matte.
public struct PathVertex : ILightTarget
{
    public Surface surface;
    public float3 albedo;
    // What it gives off by itself.
    public float3 glow;
    // For what it mirrors.
    float3 color;
    float roughness;
    Gloss gloss;

    // `lampGlow` is how much of its glow counts if it is one of the lamps that direct light comes from.
    public __init(SceneHit hit, float3 direction, RayFootprint footprint, float lampGlow)
    {
        ShadedHit shaded = ShadedHit(hit, direction, footprint);
        surface = shaded.surface;
        glow = shaded.emission();
        albedo = srgbToLinear(shaded.material.color);
        color = albedo;
        roughness = surface.foliage == Foliage::Plant ? 1 : roughnessOf(shaded.material.smoothness);
        gloss = { shaded.material.metalness, shaded.material.reflectance };
        if (hit.hasFlag(FLAG_UNLIT))
        {
            glow += albedo;
            albedo = 0;
            return;
        }

        albedo = min(albedo * shareBesideGlow(glow, albedo), MAX_ALBEDO);
        // Vanilla's block light stands in for the ReSTIR passes without them. Ores and mobs have neither.
        bool isLamp = frame.has(Feature::EmissiveLights) ? shaded.glow > 0 : surface.blockLight > 0;
        glow *= isLamp ? lampGlow : 1;
    }

    public property float3 position
    {
        get { return surface.position; }
    }

    public property bool takesHeldLight
    {
        get { return true; }
    }

    float3 lightFrom(Emitter emitter, float3 point)
    {
        return emitter.radianceAt(position, point) * emitterCosine(surface.foliage, surface.normal,
            surface.geometricNormal, directionOrZero(point - position));
    }

    public float importanceOf(Emitter emitter, float3 point)
    {
        return luminance(lightFrom(emitter, point));
    }

    // Light over pi from the sun, or what takes its place, and from lamps.
    public float3 directLight(inout RayQuery<RAY_FLAG_NONE> query, inout Random random)
    {
        PickedLight picked = pickLight(sunlight(), LAMP_CANDIDATES, random);
        return picked.unsampled + picked.radiance * picked.share(query);
    }

    float3 sunlight()
    {
        return sunlightOn(surface.foliage, surface.normal, surface.geometricNormal);
    }

    // A single shadow ray has to do for the sun and the lamps, so the brighter ones get it more often. Both share the
    // code of that ray, which is most of what some shaders consist of. `sun` is the light of the sun without shadows.
    // There are no candidates for lamps if another ray looks for them.
    PickedLight pickLight(float3 sun, uint lampCandidates, inout Random random)
    {
        PickedLight picked = PickedLight();
        picked.unsampled = lampCandidates > 0
            ? unsampledLight(position, surface.normal, surface.skyLight, surface.blockLight) : 0;
        sun *= cloudShadow(position);
        Selection lamps = Selection();
        if (lampCandidates > 0 && frame.has(Feature::EmissiveLights))
            lamps = drawEmitters(this, lampCandidates, ENTITY_CANDIDATES, random);

        float sunImportance = luminance(sun);
        float lampImportance = lamps.weight() * lamps.importance;
        float total = sunImportance + lampImportance;
        if (total <= 0)
            return picked;

        if (random.next() * total < sunImportance)
        {
            picked.radiance = sun * total / sunImportance;
            picked.direction = frame.lightDirection;
            picked.origin = surface.rayOrigin(picked.direction);
            picked.distance = frame.has(Feature::SunShadows) ? MAX_DISTANCE : 0;
            picked.mask = SUN_MASK;
            return picked;
        }

        Emitter emitter;
        if (!emitterOf(lamps.key, emitter))
            return picked;

        float3 point = emitter.samplePoint(lamps.point);
        picked.radiance = lightFrom(emitter, point) * lamps.weight() * total / lampImportance
            * lightGridCoverage(position);
        picked.origin = surface.rayOrigin(point - position);
        picked.direction = directionOrZero(point - picked.origin);
        picked.distance = emitter.distanceToCube(picked.origin, picked.direction);
        picked.mask = shadowCasters(lamps.key, false) | MASK_TRANSLUCENT;
        return picked;
    }

    // As the ray in this direction that has hit it sees it.
    VisibleSurface seenAlong(float3 direction)
    {
        VisibleSurface seen = {};
        seen.position = position;
        seen.normal = surface.normal;
        seen.geometricNormal = surface.geometricNormal;
        seen.view = -direction;
        seen.roughness = roughness;
        seen.foliage = surface.foliage;
        return seen;
    }

    // What it sends back along the ray of a reflection. Follows the light on along either what a surface mirrors or
    // what it reflects evenly, and more often along the one that is more of it.
    public float3 radiance(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, inout Random random)
    {
        PathVertex vertex = this;
        float3 light = vertex.glow;
        float3 weight = 1;
        for (uint bounce = 0;; bounce++)
        {
            if (all(vertex.albedo == 0))
                return light;

            // The shares that lit_surface.slang gives a visible surface.
            VisibleSurface seen = vertex.seenAlong(direction);
            float traced = 1 - smoothstep(MAX_TRACED_ROUGHNESS - 0.1, MAX_TRACED_ROUGHNESS, vertex.roughness);
            float3 mirrored = traced * specularReflectance(vertex.gloss.straightOn(vertex.color),
                saturate(dot(seen.normal, seen.view)), vertex.roughness);
            float3 scattered = vertex.albedo * (1 - vertex.gloss.metalness * traced) * (1 - mirrored);
            float mirrorChance = luminance(mirrored) / max(luminance(mirrored + scattered), 1e-6);
            if (mirrorChance < MIN_MIRROR_CHANCE || bounce == frame.lightBounces)
            {
                mirrorChance = 0;
                scattered = vertex.albedo;
            }

            Surface surface = vertex.surface;
            bool mirrors = random.next() < mirrorChance;
            float3 sun;
            if (mirrors)
            {
                weight *= mirrored / mirrorChance;
                sun = sunHighlight(seen);
            }
            else
            {
                weight *= scattered / (1 - mirrorChance);
                sun = vertex.sunlight();
            }

            PickedLight picked = vertex.pickLight(sun, mirrors ? 0 : LAMP_CANDIDATES, random);
            light += weight * picked.unsampled;
            picked.radiance *= weight;
            direction = mirrors ? mirror(seen, random.next2())
                : scatter(surface.normal, surface.geometricNormal, surface.foliage, random.next2());
            float3 origin = surface.rayOrigin(direction);
            light += picked.radiance * picked.share(query);
            if (bounce == frame.lightBounces)
                return light;

            float spread = mirrors ? vertex.roughness * vertex.roughness * 0.5 : DIFFUSE_SPREAD;
            RayFootprint footprint = RayFootprint.cone(direction, spread);
            SceneHit hit = trace(query, origin, direction, mirrors ? MASK_SOLID : MASK_INDIRECT, footprint);
            if (!hit.exists())
            {
                if (!mirrors)
                    return light + weight * skyLightAlong(query, origin, direction, surface.skyLight);

                return seesSky(surface.skyLight)
                    ? light + weight * reflectedSky(direction, mirrorShare(vertex.roughness), spread, 0.5) : light;
            }

            vertex = PathVertex(hit, direction, footprint, mirrors ? 1 : 0);
            light += weight * throughHaze(vertex.glow, direction, hit.distance);
            weight *= hazeTransmittance(hit.distance);
        }
    }

    // All light over pi that falls on it, except straight from the sun. The distance is that of what `noise` finds,
    // which is the direction to look for indirect light in.
    public Bounce lightBesideSun(inout RayQuery<RAY_FLAG_NONE> query, float2 noise, inout Random random)
    {
        PickedLight picked = pickLight(0, LAMP_CANDIDATES, random);
        float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        float3 origin = surface.rayOrigin(direction);
        float3 direct = picked.unsampled + picked.radiance * picked.share(query);
        Bounce found = lightAlong(query, origin, direction, surface.skyLight, random);
        found.radiance += direct;
        return found;
    }
};

// The light on a surface that no ray looks for, over pi: the least that anything gets, and vanilla's block light where
// the light grid ends.
public float3 unsampledLight(float3 position, float3 normal, float skyLight, float blockLight)
{
    return minLight(skyLight) * sourcelessShare(normal)
        + blockIllumination(blockLight) * (1 - lightGridCoverage(position));
}

// Light of the sky along a ray that has hit nothing, from a surface with this much sky light.
public float3 skyLightAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight)
{
    // Windows and deep water color it.
    return seesSky(skyLight)
        ? skyLightFrom(direction) * frame.ambientIntensity
            * lightShare(query, origin, direction, MAX_DISTANCE, MASK_TRANSLUCENT)
        : 0;
}

// Light that reaches a surface along a ray, for what it reflects evenly. `skyLight` is the surface's. The distance is
// that of the first surface, where most of it comes from. `mask` is what can get in the way.
public Bounce lightAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight,
                         inout Random random, uint mask = MASK_INDIRECT)
{
    Bounce found = { 0, MAX_DISTANCE };
    float3 weight = 1;
    for (uint bounce = 1;; bounce++)
    {
        RayFootprint footprint = RayFootprint.cone(direction, DIFFUSE_SPREAD);
        SceneHit hit = trace(query, origin, direction, mask, footprint);
        if (bounce == 1)
            found.distance = hit.distance;
        if (!hit.exists())
        {
            found.radiance += weight * skyLightAlong(query, origin, direction, skyLight);
            break;
        }

        // Other rays go to the lamps.
        PathVertex vertex = PathVertex(hit, direction, footprint, 0);
        found.radiance += weight * throughHaze(vertex.glow, direction, hit.distance);
        weight *= vertex.albedo * hazeTransmittance(hit.distance);
        if (all(weight == 0))
            break;

        PickedLight picked = vertex.pickLight(vertex.sunlight(), LAMP_CANDIDATES, random);
        found.radiance += weight * picked.unsampled;
        picked.radiance *= weight;
        Surface surface = vertex.surface;
        direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, random.next2());
        origin = surface.rayOrigin(direction);
        skyLight = surface.skyLight;
        found.radiance += picked.radiance * picked.share(query);
        if (bounce == frame.lightBounces)
            break;
    }
    found.radiance = clampRadiance(found.radiance);
    return found;
}

// Rays that get below the surface through its vertex normals come out again on top.
public float3 aboveSurface(float3 direction, float3 normal, float3 geometricNormal, Foliage foliage)
{
    // The normal of a plant or a particle has nothing to do with its quads, and both sides of them are open.
    if (foliage == Foliage::Plant || foliage == Foliage::Particle)
        return direction;

    float3 up = geometricNormal * (dot(geometricNormal, normal) >= 0 ? 1 : -1);
    return direction - 2 * min(dot(direction, up), 0) * up;
}

// A direction for light that a surface reflects evenly. Above a leaf that falls, there are more leaves in the way.
public float3 scatter(float3 normal, float3 geometricNormal, Foliage foliage, float2 noise)
{
    if (foliage == Foliage::Particle)
        return sampleSphere(noise);
    return aboveSurface(sampleCosine(normal, noise), normal, geometricNormal, foliage);
}

// A direction for light that a surface mirrors to the viewer.
public float3 mirror(VisibleSurface surface, float2 noise)
{
    float3x3 basis = basisAround(surface.normal);
    float3 localView = mul(surface.view, basis);
    localView.z = max(localView.z, 1e-3);
    float3 facet = mul(basis, sampleMicrofacet(normalize(localView), surface.roughness, noise));
    return aboveSurface(normalize(reflect(-surface.view, facet)), surface.normal, surface.geometricNormal,
        surface.foliage);
}

public float3 clampRadiance(float3 radiance)
{
    return radiance * min(1, MAX_RADIANCE / max(luminance(radiance), 1e-4));
}

// Adds the light of emissive blocks from the ReSTIR passes to indirect light, for the denoiser. Alpha is how far away
// the indirect ray has found something, or the lamp without a ray, as 0 would mean that nothing is known.
public float4 withEmissiveLight(float4 indirect, float4 emissive)
{
    return float4(denoisableLight(indirect.rgb + emissive.rgb), indirect.a > 0 ? indirect.a : emissive.a);
}
