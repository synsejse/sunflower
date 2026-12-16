// Traces one ray for the light that a surface reflects evenly and one for its highlight, lights what they hit, and adds
// the light of emissive blocks from the ReSTIR passes.
import anisotropic;
import brdf;
import clouds;
import color;
import direct_light;
import foliage;
import frame;
import hit_material;
import light_candidates;
import lighting;
import lights;
import material_response;
import noise;
import reservoir;
import sky;
import surface;
import terrain;
import tracing;
import translucent_rays;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> emissiveSpecularImage;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
[[vk::binding(8, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;

static const uint RANDOM_STREAM = 2;
// Set the rays apart from each other and from the sun's, which use the same noise.
static const uint2 DIFFUSE_NOISE_OFFSET = uint2(19, 47);
static const uint2 SPECULAR_NOISE_OFFSET = uint2(41, 11);
static const uint HIT_LIGHT_CANDIDATES = 4;
static const uint HIT_ENTITY_CANDIDATES = 2;
// Width of what a diffuse ray stands for at distance 1. Less than it really is, as blurry textures close the gaps
// between leaves.
static const float DIFFUSE_SPREAD = 0.1;
// Brighter samples than this are too rare for the denoiser to average out.
static const float MAX_RADIANCE = 12;

struct Bounce
{
    float3 radiance;
    float distance;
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
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, float spread, float emission,
                 inout Random random)
{
    ShadedHit shaded = ShadedHit(hit, direction, RayFootprint.cone(spread));
    Surface surface = shaded.surface;
    float3 albedo = srgbToLinear(shaded.material.color);
    if (hit.hasFlag(FLAG_UNLIT))
        return albedo;

    // Vanilla's light levels stand in for all further bounces.
    float3 light = directLightAt(query, hit, surface, random)
        + illumination(surface.normal, surface.skyLight, 0)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position));
    // Vanilla's block light stands in for the ReSTIR passes without them. Ores and mobs have neither.
    bool isEmitter = frame.has(Feature::EmissiveLights) ? shaded.glow > 0 : surface.blockLight > 0;
    return albedo * light + shaded.emission() * (isEmitter ? emission : 1);
}

// Rays that get below the surface through its vertex normals come out again on top.
float3 aboveSurface(float3 direction, VisibleSurface surface)
{
    // A plant's normal has nothing to do with its quads, and both sides of them are open.
    if (isPlant(surface.foliage))
        return direction;

    float3 up = surface.geometricNormal * (dot(surface.geometricNormal, surface.normal) >= 0 ? 1 : -1);
    return direction - 2 * min(dot(direction, up), 0) * up;
}

float3 clampRadiance(float3 radiance)
{
    return radiance * min(1, MAX_RADIANCE / max(luminance(radiance), 1e-4));
}

Bounce traceDiffuse(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, VisibleSurface surface, inout Random random)
{
    float2 noise = spatiotemporalNoise(pixel + DIFFUSE_NOISE_OFFSET, frame.frameIndex);
    float3 direction = aboveSurface(sampleCosine(surface.normal, noise), surface);

    // Skip the invisible first-person player so its soles don't burn dark footprints into the ground.
    SceneHit hit = trace(query, surface.rayOrigin(direction), direction, MASK_OPAQUE,
        RayFootprint.cone(DIFFUSE_SPREAD));
    if (hit.exists())
    {
        // Emissive blocks light the surface directly already.
        float3 radiance = lightFrom(query, hit, direction, DIFFUSE_SPREAD, 0, random);
        return { clampRadiance(throughHaze(radiance, direction, hit.distance)), hit.distance };
    }

    if (!seesSky(surface.skyLight))
        return { 0, MAX_DISTANCE };

    // Windows and deep water color the light of the sky too.
    float3 tint = skyShare(query, surface.rayOrigin(direction), direction);
    return { skyLightFrom(direction) * tint * frame.ambientIntensity, MAX_DISTANCE };
}

Bounce traceSpecular(inout RayQuery<RAY_FLAG_NONE> query, uint2 pixel, VisibleSurface surface, inout Random random)
{
    float2 noise = spatiotemporalNoise(pixel + SPECULAR_NOISE_OFFSET, frame.frameIndex);
    float3x3 basis = basisAround(surface.normal);
    float3 localView = mul(surface.view, basis);
    localView.z = max(localView.z, 1e-3);
    float3 facet = mul(basis, sampleMicrofacet(normalize(localView), surface.roughness, noise));
    float3 direction = aboveSurface(normalize(reflect(-surface.view, facet)), surface);

    float spread = frame.pixelSpread + surface.roughness * surface.roughness * 0.5;
    SceneHit hit = trace(query, surface.rayOrigin(direction), direction, MASK_OPAQUE | MASK_SHADOW_ONLY,
        RayFootprint.cone(spread));
    if (hit.exists())
    {
        float3 radiance = lightFrom(query, hit, direction, spread, 1 - directSpecularShare(surface.roughness), random);
        return { clampRadiance(radiance), hit.distance };
    }

    if (!seesSky(surface.skyLight))
        return { 0, MAX_DISTANCE };

    // Rays from rough surfaces would rarely find the sun, so the composite pass adds its highlight there.
    // With Integrated PBR+ it does everywhere.
    float discShare = frame.has(Feature::IntegratedPbr) ? 0 : mirrorShare(surface.roughness);
    float3 sky = reflectedSky(direction, discShare, noise.x);
    if (frame.has(Feature::Clouds))
    {
        CloudLayer clouds = reflectedClouds(surface.position, direction, random.next());
        sky = clampRadiance(gammaToLinear(clouds.air.over(linearToGamma(sky))));
    }
    return { sky, MAX_DISTANCE };
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    if (!isLit(albedoImage[pixel].a))
    {
        diffuseOutput[pixel] = 0;
        specularOutput[pixel] = 0;
        return;
    }

    VisibleSurface surface = loadVisibleSurface(pixel);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;
    Bounce diffuse = { 0, MAX_DISTANCE };
    Bounce specular = { 0, MAX_DISTANCE };
    if (frame.has(Feature::DiffuseGi))
        diffuse = traceDiffuse(query, pixel, surface, random);
    if (frame.has(Feature::SpecularReflections) && !isMatte(surface.roughness) && !isPlant(surface.foliage))
        specular = traceSpecular(query, pixel, surface, random);

    if (frame.has(Feature::EmissiveLights))
    {
        diffuse.radiance += emissiveDiffuseImage[pixel].rgb;
        specular.radiance += clampRadiance(emissiveSpecularImage[pixel].rgb);
    }
    diffuseOutput[pixel] = float4(diffuse.radiance, diffuse.distance);
    specularOutput[pixel] = float4(specular.radiance, specular.distance);
}
