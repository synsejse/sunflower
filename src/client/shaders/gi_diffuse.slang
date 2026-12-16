// Traces one ray for the light that a surface reflects evenly, lights what it hits, and adds the light of emissive
// blocks from the ReSTIR passes.
import anisotropic;
import brdf;
import frame;
import gi_bounce;
import lighting;
import noise;
import radiance_cache;
import surface;
import terrain;
import tracing;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;

static const uint RANDOM_STREAM = 2;
// Sets the ray apart from that of gi_specular.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);

// What the surface that a ray hit sends back along it.
float3 lightFrom(inout RayQuery<RAY_FLAG_NONE> query, SceneHit hit, float3 direction, uint2 pixel)
{
    // Emissive blocks light the first surface directly already.
    Reflector reflector = Reflector(hit, direction, DIFFUSE_SPREAD, 0);
    CachedLight cached = reflector.cachedLight();
    if (cached.isWarm())
        return reflector.cachedRadiance(cached.total());

    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    return reflector.radiance(reflector.directLight(query, random) + reflector.vanillaIndirectLight());
}

Bounce traceDiffuse(uint2 pixel, VisibleSurface surface)
{
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
    float3 direction = aboveSurface(
        sampleCosine(surface.normal, noise), surface.normal, surface.geometricNormal, surface.foliage);
    float3 origin = surface.rayOrigin(direction);

    // Skip the invisible first-person player so its soles don't burn dark footprints into the ground.
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, RayFootprint.cone(DIFFUSE_SPREAD));
    if (!hit.exists())
        return { skyLightAlong(query, origin, direction, surface.skyLight), MAX_DISTANCE };

    float3 radiance = lightFrom(query, hit, direction, pixel);
    return { clampRadiance(throughHaze(radiance, direction, hit.distance)), hit.distance };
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
        return;
    }

    Bounce bounce = { 0, MAX_DISTANCE };
    if (frame.has(Feature::DiffuseGi))
        bounce = traceDiffuse(pixel, loadVisibleSurface(pixel));
    if (frame.has(Feature::EmissiveLights))
        bounce.radiance += emissiveDiffuseImage[pixel].rgb;
    diffuseOutput[pixel] = float4(bounce.radiance, bounce.distance);
}
