// Traces one ray for the light that a surface reflects evenly, and adds the light of emissive blocks from the ReSTIR DI
// passes. Runs once for each of frame.indirectRays: a loop over them would slow down even a single one. The ReSTIR PT
// passes do both in its place with that setting.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import lighting.indirect.light_path;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
// Where that light comes from on average, times how bright it is, for relief_light.slang. Has that of emissive blocks
// already. Only valid with Feature.SmoothRelief.
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> directionOutput;

struct RayIndex
{
    // The first one starts the image, all others add to it.
    uint value;
};
[[vk::push_constant]] ConstantBuffer<RayIndex> rayIndex;

static const uint RANDOM_STREAM = 6;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    if (!reflectsLamps(albedoImage[pixel].a))
    {
        diffuseOutput[pixel] = 0;
        if (frame.has(Feature::SmoothRelief))
            directionOutput[pixel] = 0;
        return;
    }

    // Each ray brings its share of the average.
    float4 indirect = 0;
    float3 incoming = 0;
    if (frame.has(Feature::DiffuseGi))
    {
        VisibleSurface surface = loadVisibleSurface(pixel);
        uint sampleIndex = frame.frameIndex * frame.indirectRays + rayIndex.value;
        float2 noise = spatiotemporalNoise(pixel + INDIRECT_NOISE_OFFSET, sampleIndex);
        float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        Random random = Random(pixel, sampleIndex, RANDOM_STREAM);
        RayQuery<RAY_FLAG_NONE> query;
        Bounce bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, random);
        indirect = float4(bounce.radiance, bounce.distance) / frame.indirectRays;
        incoming = direction * luminance(denoisableLight(bounce.radiance)) / frame.indirectRays;
    }

    if (rayIndex.value > 0)
    {
        float4 before = diffuseOutput[pixel];
        diffuseOutput[pixel] = float4(denoisableLight(before.rgb + indirect.rgb), before.a + indirect.a);
    }
    else
        diffuseOutput[pixel] = withEmissiveLight(indirect,
            frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0);
    if (frame.has(Feature::SmoothRelief))
    {
        // That of emissive blocks is there already.
        bool addsUp = rayIndex.value > 0 || frame.has(Feature::EmissiveLights);
        directionOutput[pixel] = float4(incoming + (addsUp ? directionOutput[pixel].xyz : 0), 0);
    }
}
