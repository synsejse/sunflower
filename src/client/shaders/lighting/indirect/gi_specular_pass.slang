// Traces one ray for the highlight of each glossy surface, lights what it hits, and adds the highlights of emissive
// blocks from the ReSTIR passes.
import air.air_layer;
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import foliage.foliage;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import lighting.direct_light;
import lighting.indirect.gi_bounce;
import lighting.radiance_cache.radiance_cache;
import lighting.surface_lighting;
import material.brdf;
import material.material_response;
import sky.clouds;
import sky.sky;
import translucency.reflection;

// Spatial DI wrote this pixel's emissive highlight before the compute barrier.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;

static const uint RANDOM_STREAM = 4;
// Sets the ray apart from that of gi_diffuse_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(41, 11);

// What the surface that a ray hit sends back along it.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, float spread, float emission,
                 inout Random random)
{
    Reflector reflector = Reflector(hit, direction, RayFootprint.cone(direction, spread), emission);
    Surface surface = reflector.surface;
    float3 indirect = reflector.standInIndirectLight();
    if (reflector.isCacheable())
    {
        // Anywhere within half a cell, or mirrors would show the edges between them.
        CachePlace place = CachePlace(surface.position, surface.geometricNormal, surface.foliage);
        float cellSize = place.cell().size;
        float3 offset = (float3(random.next2(), random.next()) - 0.5) * min(cellSize, hit.distance);
        CachePlace nearby = place;
        nearby.position += offset - dot(offset, surface.geometricNormal) * surface.geometricNormal;
        CachedLight cached = nearby.cell().load();
        if (!cached.isWarm())
            cached = lightForHit(place);

        // Only blurry reflections hide that the cache knows no edges of shadows.
        if (cached.isWarm() && hit.distance * spread > cellSize)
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
    RayFootprint footprint = RayFootprint.cone(direction, spread);
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;
    AirLayer layers;
    SceneHit hit = traceReflection(query, surface.rayOrigin(direction), direction, footprint, layers);
    float3 color = 0;
    if (hit.exists())
    {
        float emission = 1 - directSpecularShare(surface.roughness);
        color = linearToGamma(lightFrom(query, hit, direction, spread, emission, random));
    }
    else if (seesSky(surface.skyLight))
    {
        // Rough surfaces rarely find the sun, so the composite pass adds its highlight there. With Integrated
        // PBR+ it does everywhere.
        float discShare = frame.has(Feature::IntegratedPbr) ? 0 : mirrorShare(surface.roughness);
        color = linearToGamma(reflectedSky(direction, discShare, noise.x));
        if (frame.has(Feature::Clouds))
            color = reflectedClouds(surface.position, direction, random.next()).air.over(color);
    }
    return { clampRadiance(gammaToLinear(layers.over(color))), hit.distance };
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float kind = albedoImage[pixel].a;
    float roughness = normalRoughnessImage[pixel].w;
    if (!isLit(kind) || isMatte(roughness) || isPlant(decodeFoliage(motionVectorImage[pixel].w)))
    {
        specularOutput[pixel] = 0;
        return;
    }

    Bounce bounce = { 0, 0 };
    if (frame.has(Feature::SpecularReflections))
        bounce = traceSpecular(pixel, loadVisibleSurface(pixel));

    float4 emissive = frame.has(Feature::EmissiveLights) ? specularOutput[pixel] : 0;
    emissive.rgb = clampRadiance(emissive.rgb);
    specularOutput[pixel] = withEmissiveLight(float4(bounce.radiance, bounce.distance), emissive);
}
