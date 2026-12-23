// Follows light back from a surface, as any path tracer does: to what a ray hits, to the sun or a lamp from there, and
// on along another ray. The radiance cache ends a path early and stands for all of its further bounces.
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
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import material.brdf;
import material.hit_material;
import sky.clouds;
import sky.sky;
import translucency.translucent_rays;

// Surfaces in a reflection count as matte if what they mirror is less than this share of what they reflect.
static const float MIN_MIRROR_CHANCE = 0.1;
// How many more surfaces a reflection goes on to from the first one it shows, along what that mirrors, or to find its
// light where the radiance cache doesn't know it.
static const uint MAX_BOUNCES = 1;
// The same for paths that find light for the cache.
static const uint MAX_CACHE_BOUNCES = 2;
// How often such a path ends on the first surface that it hits, if the cache knows that. Otherwise it finds the light
// there anew.
static const float FIRST_LOOKUP_SHARE = 0.5;
// How often it looks for a lamp from each surface. There are few such paths, and many pixels share what one finds.
static const uint CACHE_LIGHT_SAMPLES = 2;
// From how many nearby lamps it picks one. A surface that is centimeters from one of them, like the metal of a lantern,
// gets almost all its light from that one, and would flicker if it was rarely among them.
static const uint CACHE_LAMP_CANDIDATES = 16;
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

// The light that a surface sends back along a ray which has hit it.
public struct FoundLight
{
    public float3 light;
    // Whether that is all of it. Otherwise a path that goes on finds the rest.
    public bool isAll;
};

public struct Bounce
{
    public float3 radiance;
    public float distance;
};

// A surface that a path has hit. Only reflections of it show what it mirrors. All other paths take it as matte.
public struct PathVertex : ILightTarget
{
    public Surface surface;
    public float3 albedo;
    // What it gives off by itself.
    float3 glow;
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
            glow = albedo;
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

    CachePlace place()
    {
        return CachePlace(position, surface.geometricNormal, surface.foliage);
    }

    // From the sun, or what takes its place, and from lamps. A single shadow ray has to do for one of them, so the
    // brighter ones get it more often. Both share the code of that ray, which is most of what some shaders consist of.
    float3 directLight(inout RayQuery<RAY_FLAG_NONE> query, uint lampCandidates, inout Random random)
    {
        float3 sun = sunlightOn(surface.foliage, surface.normal, surface.geometricNormal);
        return directLight(query, sun, lampCandidates, random);
    }

    // The same with `sun` as the light of the sun, and without lamps if another ray looks for them.
    float3 directLight(inout RayQuery<RAY_FLAG_NONE> query, float3 sun, uint lampCandidates, inout Random random)
    {
        float3 light = lampCandidates > 0 ? unsampledLight(position, surface.skyLight, surface.blockLight) : 0;
        sun *= cloudShadow(position);
        Selection lamps = Selection();
        if (lampCandidates > 0 && frame.has(Feature::EmissiveLights))
            lamps = drawEmitters(this, lampCandidates, ENTITY_CANDIDATES, random);

        float sunImportance = luminance(sun);
        float lampImportance = lamps.weight() * lamps.importance;
        float total = sunImportance + lampImportance;
        if (total <= 0)
            return light;

        float3 found = sun * total / sunImportance;
        float3 direction = frame.lightDirection;
        float3 origin = surface.rayOrigin(direction);
        float distance = frame.has(Feature::SunShadows) ? MAX_DISTANCE : 0;
        uint mask = SUN_MASK;
        if (random.next() * total >= sunImportance)
        {
            Emitter emitter;
            if (!emitterOf(lamps.key, emitter))
                return light;

            float3 point = emitter.samplePoint(lamps.point);
            found = lightFrom(emitter, point) * lamps.weight() * total / lampImportance * lightGridCoverage(position);
            origin = surface.rayOrigin(point - position);
            direction = directionOrZero(point - origin);
            distance = emitter.distanceToCube(origin, direction);
            mask = shadowCasters(lamps.key, false) | MASK_TRANSLUCENT;
        }
        return light + found * lightShare(query, origin, direction, distance, mask);
    }

    // All light over pi that arrives here, if the radiance cache knows it, for a beam that is `width` wide. A cell can
    // reach around a corner or into a shadow, so a beam that is narrower than that often has to find the light itself.
    CachedLight cachedLight(float width, inout Random random)
    {
        return random.next() * cellSizeAt(position, random) < width ? place().load(random) : CachedLight.none();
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

    // What it sends back along the ray of a reflection, whose beam is `width` wide here. Follows the light on along
    // either what a surface mirrors or what it reflects evenly, and more often along the one that is more of it.
    public float3 radiance(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, float width, inout Random random)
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
            if (mirrorChance < MIN_MIRROR_CHANCE || bounce == MAX_BOUNCES)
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
                CachedLight cached = vertex.cachedLight(width, random);
                if (cached.isKnown)
                    return light + weight * cached.light;

                sun = sunlightOn(surface.foliage, surface.normal, surface.geometricNormal);
            }

            light += weight * vertex.directLight(query, sun, mirrors ? 0 : LAMP_CANDIDATES, random);
            if (bounce == MAX_BOUNCES)
                return light;

            direction = mirrors ? mirror(seen, random.next2())
                : scatter(surface.normal, surface.geometricNormal, surface.foliage, random.next2());
            float spread = mirrors ? vertex.roughness * vertex.roughness * 0.5 : 1;
            float3 origin = surface.rayOrigin(direction);
            RayFootprint footprint = RayFootprint.cone(direction, mirrors ? spread : DIFFUSE_SPREAD);
            SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, footprint);
            if (!hit.exists())
            {
                if (!mirrors)
                    return light + weight * skyLightAlong(query, origin, direction, surface.skyLight);

                return seesSky(surface.skyLight)
                    ? light + weight * reflectedSky(direction, mirrorShare(vertex.roughness), 0.5) : light;
            }

            vertex = PathVertex(hit, direction, footprint, mirrors ? 1 : 0);
            light += weight * throughHaze(vertex.glow, direction, hit.distance);
            weight *= hazeTransmittance(hit.distance);
            width += hit.distance * spread;
        }
    }

    // The same for diffuse light, but only from the first surface on if the cache doesn't know it.
    public FoundLight diffuseLight(inout RayQuery<RAY_FLAG_NONE> query, float width, inout Random random)
    {
        if (all(albedo == 0))
            return { glow, true };

        CachedLight cached = cachedLight(width, random);
        float3 light = cached.isKnown ? cached.light : directLight(query, LAMP_CANDIDATES, random);
        return { glow + albedo * light, cached.isKnown };
    }

    // All light over pi that falls on it, except straight from the sun. The distance is that of what `noise` finds,
    // which is the direction to look for indirect light in.
    public Bounce lightBesideSun(inout RayQuery<RAY_FLAG_NONE> query, float2 noise, inout Random random)
    {
        float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        Bounce found = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random);
        found.radiance += directLight(query, 0, LAMP_CANDIDATES, random);
        return found;
    }
};

// The light on a surface that no ray looks for, over pi: the least that anything gets, and vanilla's block light where
// the light grid ends.
public float3 unsampledLight(float3 position, float skyLight, float blockLight)
{
    return minLight(skyLight) + blockIllumination(blockLight) * (1 - lightGridCoverage(position));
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

// Light that reaches a surface along a ray, for what it reflects evenly. `skyLight` is the surface's.
public Bounce lightAlong(inout RayQuery<RAY_FLAG_NONE> query, float3 origin, float3 direction, float skyLight,
                         inout Random random)
{
    RayFootprint footprint = RayFootprint.cone(direction, DIFFUSE_SPREAD);
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, footprint);
    if (!hit.exists())
        return { clampRadiance(skyLightAlong(query, origin, direction, skyLight)), MAX_DISTANCE };

    // Other rays go to the lamps. In the few places where the cache doesn't know the light, that of further bounces is
    // too little to be missed.
    PathVertex vertex = PathVertex(hit, direction, footprint, 0);
    float3 light = vertex.diffuseLight(query, hit.distance, random).light;
    return { clampRadiance(throughHaze(light, direction, hit.distance)), hit.distance };
}

// The same for the radiance cache, on from a surface that `path` has met, or from what isn't in the cache. Goes on
// along further rays until the cache knows the rest.
public void followForCache(inout RayQuery<RAY_FLAG_NONE> query, inout CachePath path, float3 origin, float3 direction,
                           float skyLight, inout Random random)
{
    for (uint bounce = 0; bounce < MAX_CACHE_BOUNCES; bounce++)
    {
        RayFootprint footprint = RayFootprint.cone(direction, DIFFUSE_SPREAD);
        SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, footprint);
        if (!hit.exists())
        {
            path.add(skyLightAlong(query, origin, direction, skyLight));
            return;
        }

        PathVertex vertex = PathVertex(hit, direction, footprint, 0);
        path.add(throughHaze(vertex.glow, direction, hit.distance));
        if (all(vertex.albedo == 0))
            return;

        path.carry(hazeTransmittance(hit.distance));
        bool mayEnd = bounce > 0 || random.next() < FIRST_LOOKUP_SHARE;
        CachedLight cached = mayEnd ? vertex.place().load(random) : CachedLight.none();
        if (cached.isKnown)
        {
            path.add(vertex.albedo * cached.light);
            return;
        }

        float3 light = 0;
        for (uint i = 0; i < CACHE_LIGHT_SAMPLES; i++)
            light += vertex.directLight(query, CACHE_LAMP_CANDIDATES, random) / CACHE_LIGHT_SAMPLES;
        if (!path.meet(vertex.place(), light, vertex.albedo, random))
            return;

        Surface surface = vertex.surface;
        direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, random.next2());
        origin = surface.rayOrigin(direction);
        skyLight = surface.skyLight;
    }
}

// Rays that get below the surface through its vertex normals come out again on top.
public float3 aboveSurface(float3 direction, float3 normal, float3 geometricNormal, Foliage foliage)
{
    // A plant's normal has nothing to do with its quads, and both sides of them are open.
    if (foliage == Foliage::Plant)
        return direction;

    float3 up = geometricNormal * (dot(geometricNormal, normal) >= 0 ? 1 : -1);
    return direction - 2 * min(dot(direction, up), 0) * up;
}

// A direction for light that a surface reflects evenly.
public float3 scatter(float3 normal, float3 geometricNormal, Foliage foliage, float2 noise)
{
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
