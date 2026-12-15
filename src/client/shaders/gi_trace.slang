// Traces one ray for the light that a surface reflects evenly and one for its highlight, lights what they hit, and adds
// the light of emissive blocks from the ReSTIR passes.
import brdf;
import clouds;
import color;
import direct_light;
import foliage;
import frame;
import hit_material;
import ipbr;
import lighting;
import lights;
import material_response;
import noise;
import reservoir;
import sky;
import surface;
import terrain;
import tracing;
// --- Milestone #9 ---
import entity_effects;
import scene_effects;
// --- End of Milestone #9 ---
import translucent_rays;

// Empty without frame.emissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<float4> emissiveSpecularImage;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
[[vk::binding(8, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;

static const uint RANDOM_STREAM = 2;
// Set the rays apart from each other and from the sun's, which use the same noise.
static const uint2 DIFFUSE_NOISE_OFFSET = uint2(19, 47);
static const uint2 SPECULAR_NOISE_OFFSET = uint2(41, 11);
static const uint HIT_LIGHT_CANDIDATES = 4;
// --- Milestone #9 ---
static const uint HIT_ENTITY_CANDIDATES = 2;
// --- End of Milestone #9 ---
static const float HIT_BIAS = 1e-3;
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

// Direct light on a point that a ray hit, from the sun (or what takes its place) or one emitter. A single shadow ray
// has to do, so the brighter one gets it more often.
float3 directLightAt(inout RayQuery<RAY_FLAG_NONE> query, Surface surface, inout Random random)
{
    float3 position = surface.position + surface.geometricNormal * HIT_BIAS;
    // --- Milestone #6 + #7 ---
    float3 sun = (surface.foliage != FOLIAGE_NONE
        ? foliageSunlight(surface.foliage, surface.normal, length(surface.position))
        : directRadiance() * directCosine(surface.normal)) * cloudShadow(position);

    Selection selection = Selection();
    if (frame.emissiveLights != 0)
    {
        LightCell cell = LightCell(position);
        for (uint i = 0; i < HIT_LIGHT_CANDIDATES && !cell.isEmpty(); i++)
        {
            uint key;
            float probability;
            Emitter emitter = cell.draw(random, key, probability);
            float2 offset = random.next2();
            float3 point = emitter.samplePoint(offset);
            float value = luminance(emitter.radianceAt(position, point))
                * emitterCosine(surface.foliage, surface.normal, normalize(point - position));
            selection.add(random, key, offset, value, value / (probability * HIT_LIGHT_CANDIDATES));
        }

        // --- Milestone #9 ---
        uint entityDraws = min(sceneEffects.entityLightCount, HIT_ENTITY_CANDIDATES);
        for (uint draw = 0; draw < entityDraws; draw++)
        {
            uint key;
            float probability;
            Emitter emitter = drawEntityLight(draw, entityDraws, random, key, probability);
            float2 offset = random.next2();
            float3 point = emitter.samplePoint(offset);
            float value = emitter.range <= 0 ? 0 : luminance(emitter.radianceAt(position, point))
                * max(dot(surface.normal, normalize(point - position)), 0);
            selection.add(random, key, offset, value, value / (probability * entityDraws));
        }
        // --- End of Milestone #9 ---
    }

    float sunImportance = luminance(sun);
    float emitterImportance = selection.weight() * selection.importance;
    float total = sunImportance + emitterImportance;
    if (total <= 0)
        return 0;

    if (random.next() * total < sunImportance)
    {
        // --- Milestone #7 + #3 ---
        if (surface.foliage != FOLIAGE_NONE)
        {
            bool shaded = frame.sunShadows != 0 && isFoliageShaded(query,
                foliageRayOrigin(surface.position, surface.geometricNormal, frame.lightDirection, HIT_BIAS),
                surface.foliage, surface.geometricNormal, surface.skyLight);
            return shaded ? 0 : sun * total / sunImportance;
        }
        return sun * sunShare(query, position, surface.skyLight) * total / sunImportance;
    }

    Emitter emitter;
    if (!emitterOf(selection.key, emitter))
        return 0;

    float3 point = emitter.samplePoint(selection.point);
    float3 emitterDirection = normalize(point - position);
    // --- Milestone #7 + #3 ---
    float3 origin = surface.foliage != FOLIAGE_NONE
        ? foliageRayOrigin(surface.position, surface.geometricNormal, emitterDirection, HIT_BIAS)
        : position;
    float3 tint = emitterTint(query, origin, selection.key, emitter, point);
    if (all(tint <= 0))
        return 0;

    float3 light = tint * emitter.radianceAt(position, point)
        * emitterCosine(surface.foliage, surface.normal, emitterDirection);
    return light * selection.weight() * total / emitterImportance * lightGridCoverage(position);
}

// Light that arrives from a direction by way of the surface there. `emission` is how much of its own glow to count if it
// is an emissive block, whose light the ReSTIR passes have already found.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, float spread, float emission,
                 inout Random random)
{
    // --- Milestone #7 + #4 + #9 ---
    Surface surface = foliageSurface(hit.surface(direction));
    IpbrMaterial material = materialOf(hit, surface, direction, hit.distance * spread);
    material.evaluate();
    material.color *= foliageTint(surface);
    material.color = withEntityEffects(surface, material.color);
    float3 albedo = material.color;
    // ---
    if (hit.hasFlag(FLAG_UNLIT))
        return srgbToLinear(albedo);

    // Vanilla's light levels stand in for all further bounces.
    float3 light = directLightAt(query, surface, random) + ambientIllumination(surface.normal, surface.skyLight)
        + blockIllumination(surface.blockLight) * (1 - lightGridCoverage(surface.position)) + minLight(surface.skyLight);
    float3 radiance = srgbToLinear(albedo) * light;
    // --- Milestone #4 + #9 ---
    float glow = hit.hasFlag(FLAG_DYNAMIC)
        ? selfLitGlow(surface)
        : blockGlow(surface.position, surface.geometricNormal, surface.blockLight);
    // Vanilla's block light stands in for the ReSTIR passes without them. Ores and mobs have neither.
    bool isEmitter = frame.emissiveLights != 0 ? glow > 0 : surface.blockLight > 0;
    return radiance + emittedRadiance(material, glow) * (isEmitter ? emission : 1);
    // ---
}

// Rays that get below the surface through its vertex normals come out again on top.
float3 aboveSurface(float3 direction, VisibleSurface surface)
{
    // --- Milestone #7 ---
    // A plant's normal has nothing to do with its quads, and both sides of them are open.
    if (isPlant(surface.foliage))
        return direction;
    // --- Milestone #7 end ---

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

    SceneHit hit, unused;
    trace(query, surface.rayOrigin(direction), direction, RAY_FLAG_NONE, MASK_OPAQUE | MASK_SHADOW_ONLY,
        DIFFUSE_SPREAD, hit, unused);
    if (hit.distance < MAX_DISTANCE)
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
    SceneHit hit, unused;
    trace(query, surface.rayOrigin(direction), direction, RAY_FLAG_NONE, MASK_OPAQUE | MASK_SHADOW_ONLY,
        spread, hit, unused);
    if (hit.distance < MAX_DISTANCE)
    {
        float3 radiance = lightFrom(query, hit, direction, spread, 1 - directSpecularShare(surface.roughness), random);
        return { clampRadiance(radiance), hit.distance };
    }

    if (!seesSky(surface.skyLight))
        return { 0, MAX_DISTANCE };

    // Rays from rough surfaces would rarely find the sun, so the composite pass adds its highlight there.
    // With Integrated PBR+ it does everywhere.
    float discShare = frame.hasMaterials(MATERIALS_INTEGRATED_PBR) ? 0 : mirrorShare(surface.roughness);
    float3 sky = reflectedSky(direction, discShare, noise.x);
    // Milestone #6
    if (frame.clouds != 0)
        sky = clampRadiance(evaluateCloudsForReflection(sky, surface.position, direction, random.next()));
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
    if (frame.diffuseGi != 0)
        diffuse = traceDiffuse(query, pixel, surface, random);
    if (frame.specularReflections != 0 && !isMatte(surface.roughness) && !isPlant(surface.foliage))
        specular = traceSpecular(query, pixel, surface, random);

    float4 emissiveDiffuse = frame.emissiveLights != 0 ? emissiveDiffuseImage[pixel] : 0;
    float4 emissiveSpecular = frame.emissiveLights != 0 ? emissiveSpecularImage[pixel] : 0;
    emissiveSpecular.rgb = clampRadiance(emissiveSpecular.rgb);
    diffuseOutput[pixel] = float4(diffuse.radiance + emissiveDiffuse.rgb, diffuse.distance);
    specularOutput[pixel] = float4(specular.radiance + emissiveSpecular.rgb, specular.distance);
}
