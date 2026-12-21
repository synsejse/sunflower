// Traces one ray for the highlight of each glossy surface, lights what it hits, and adds the highlights of emissive
// blocks from the ReSTIR passes.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.denoised_light;
import lighting.direct_light;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import material.brdf;
import material.material_response;
import sky.clouds;
import sky.sky;

// Spatial DI wrote this pixel's emissive highlight before the compute barrier.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;

static const uint RANDOM_STREAM = 4;
// Sets the ray apart from that of gi_diffuse_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(41, 11);

// Whether a lit surface shows any reflection. Most of the world doesn't, so this reads no more than it has to.
bool isGlossy(uint2 pixel)
{
    return frame.has(Feature::SpecularReflections) && !isMatte(normalRoughnessImage[pixel].w)
        && !isPlant(decodeFoliage(motionVectorImage[pixel].w));
}

// What the surface that a ray hit sends back along it.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, float spread, float emission,
                 inout Random random)
{
    Reflector reflector = Reflector(hit, direction, spread, emission);
    Surface surface = reflector.surface;
    float3 indirect = reflector.standInIndirectLight();
    if (reflector.isCacheable())
    {
        // Anywhere within half a cell, or mirrors would show the edges between them.
        CacheCell cell = CacheCell(surface.position, surface.geometricNormal, surface.foliage);
        float3 offset = (float3(random.next2(), random.next()) - 0.5) * cell.size;
        offset -= dot(offset, surface.geometricNormal) * surface.geometricNormal;
        CachedLight cached =
            CacheCell(surface.position + offset, surface.geometricNormal, surface.foliage).load();
        if (!cached.isWarm())
            cached = cell.load();

        // Only blurry reflections hide that the cache knows no edges of shadows.
        if (cached.isWarm() && hit.distance * spread > cell.size)
            return reflector.cachedRadiance(cached.total());
        if (cached.isWarm())
            indirect = cached.indirect;
    }

    return reflector.radiance(reflector.directLight(query, random) + indirect);
}

Bounce traceSpecular(uint2 pixel, VisibleSurface surface)
{
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
    float3x3 basis = basisAround(surface.normal);
    float3 localView = mul(surface.view, basis);
    localView.z = max(localView.z, 1e-3);
    float3 facet = mul(basis, sampleMicrofacet(normalize(localView), surface.roughness, noise));
    float3 direction = aboveSurface(normalize(reflect(-surface.view, facet)), surface.normal, surface.geometricNormal,
        surface.foliage);

    float spread = frame.pixelSpread + surface.roughness * surface.roughness * 0.5;
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;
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
        specularOutput[pixel] = 0;
        return;
    }

    Bounce bounce = { 0, 0 };
    if (isGlossy(pixel))
        bounce = traceSpecular(pixel, loadVisibleSurface(pixel));

    float4 emissive = frame.has(Feature::EmissiveLights) ? specularOutput[pixel] : 0;
    emissive.rgb = clampRadiance(emissive.rgb);
    specularOutput[pixel] = toDenoiser(float4(bounce.radiance, bounce.distance), emissive, viewZImage[pixel],
        normalRoughnessImage[pixel].w);
}
