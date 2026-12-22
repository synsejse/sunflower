// Traces one ray for the light that a surface reflects evenly, and adds the light of emissive blocks from the ReSTIR DI
// passes.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.ray_traversal;
import lighting.indirect.light_path;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;

static const uint RANDOM_STREAM = 6;
// Sets the ray apart from that of gi_specular_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);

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

    Bounce bounce = { 0, 0 };
    if (frame.has(Feature::DiffuseGi))
    {
        VisibleSurface surface = loadVisibleSurface(pixel);
        float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, frame.frameIndex);
        float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
        RayQuery<RAY_FLAG_NONE> query;
        bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, false, random);
    }

    float4 emissive = frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0;
    diffuseOutput[pixel] = withEmissiveLight(float4(bounce.radiance, bounce.distance), emissive);
}
