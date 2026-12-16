// Traces one ray for the light that a surface reflects evenly, lights what it hits, and adds the light of emissive
// blocks from the ReSTIR passes.
import anisotropic;
import brdf;
import frame;
import gi_bounce;
import lighting;
import noise;
import sky;
import surface;
import terrain;
import tracing;
import translucent_rays;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;

static const uint RANDOM_STREAM = 2;
// Sets the ray apart from that of gi_specular.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);
// Width of what a diffuse ray stands for at distance 1. Less than it really is, as blurry textures close the gaps
// between leaves.
static const float DIFFUSE_SPREAD = 0.1;

Bounce traceDiffuse(uint2 pixel, VisibleSurface surface)
{
    float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
    float3 direction = aboveSurface(sampleCosine(surface.normal, noise), surface);

    // Skip the invisible first-person player so its soles don't burn dark footprints into the ground.
    RayQuery<RAY_FLAG_NONE> query;
    SceneHit hit = trace(query, surface.rayOrigin(direction), direction, MASK_OPAQUE,
        RayFootprint.cone(DIFFUSE_SPREAD));
    if (hit.exists())
    {
        // Emissive blocks light the surface directly already.
        Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
        float3 radiance = lightFrom(query, hit, direction, DIFFUSE_SPREAD, 0, random);
        return { clampRadiance(throughHaze(radiance, direction, hit.distance)), hit.distance };
    }

    if (!seesSky(surface.skyLight))
        return { 0, MAX_DISTANCE };

    // Windows and deep water color the light of the sky too.
    float3 tint = skyShare(query, surface.rayOrigin(direction), direction);
    return { skyLightFrom(direction) * tint * frame.ambientIntensity, MAX_DISTANCE };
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
