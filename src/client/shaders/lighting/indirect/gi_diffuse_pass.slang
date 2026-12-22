// Traces one ray for the light that a surface reflects evenly, and adds the light of emissive blocks from the ReSTIR DI
// passes. Runs once for each of frame.indirectRays. The ReSTIR GI passes do both in its place with that setting.
import common.color;
import common.frame;
import common.gbuffer_surface;
import lighting.emissive.lamp_outliers;
import lighting.indirect.indirect_ray;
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

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    if (!isLit(albedoImage[pixel].a))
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
        IndirectRay ray = IndirectRay(pixel, loadVisibleSurface(pixel), rayIndex.value, 0);
        indirect = float4(ray.bounce.radiance, ray.bounce.distance) / frame.indirectRays;
        incoming = ray.direction * luminance(denoisableLight(ray.bounce.radiance)) / frame.indirectRays;
    }

    if (rayIndex.value > 0)
    {
        float4 before = diffuseOutput[pixel];
        diffuseOutput[pixel] = float4(denoisableLight(before.rgb + indirect.rgb), before.a + indirect.a);
    }
    else
        diffuseOutput[pixel] = withEmissiveLight(indirect, emissiveLightAt(emissiveDiffuseImage, pixel));
    if (frame.has(Feature::SmoothRelief))
    {
        // That of emissive blocks is there already.
        bool addsUp = rayIndex.value > 0 || frame.has(Feature::EmissiveLights);
        directionOutput[pixel] = float4(incoming + (addsUp ? directionOutput[pixel].xyz : 0), 0);
    }
}
