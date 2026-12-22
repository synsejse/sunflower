// Traces one ray for the light that a surface reflects evenly, and adds the light of emissive blocks from the ReSTIR DI
// passes. Runs once for each of frame.indirectRays: a loop over them would slow down even a single one.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.noise;
import geometry.ray_traversal;
import lighting.indirect.light_path;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
// Where that light comes from on average, times how bright it is, for relief_light.slang. Has that of emissive blocks
// already. Only valid with Feature.SmoothRelief.
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> directionOutput;

struct IndirectRay
{
    // The first one starts the image, all others add to it.
    uint index;
};
[[vk::push_constant]] ConstantBuffer<IndirectRay> ray;

static const uint RANDOM_STREAM = 6;
// Sets the ray apart from that of gi_specular_pass.slang and from the sun's, which use the same noise.
static const uint2 NOISE_OFFSET = uint2(19, 47);
// How much brighter the lamp of a pixel may be than the second brightest around it, with Feature.RadianceStyleReuse.
static const float MAX_LAMP_GAIN = 8;
// How far the pixels around it are that it is compared with, and how many of them have to be on the same surface and
// have a lamp.
static const int LAMP_SPACING = 2;
static const uint MIN_ALIKE = 5;
static const uint MIN_LIT = 4;
// What counts as the same surface: the cosine between normals, and the difference in depth relative to it.
static const float MIN_NORMAL_COSINE = 0.9;
static const float MAX_DEPTH_DIFFERENCE = 0.02;

// Light of an emissive block without the rare samples that are far brighter than all around them.
float3 withoutOutlier(uint2 pixel, float3 light)
{
    float3 normal = normalRoughnessImage[pixel].xyz;
    float viewZ = viewZImage[pixel];
    float brightest = 0;
    float secondBrightest = 0;
    uint alike = 0;
    uint lit = 0;
    for (int y = -1; y <= 1; y++)
    {
        for (int x = -1; x <= 1; x++)
        {
            int2 neighbor = int2(pixel) + int2(x, y) * LAMP_SPACING;
            if (x == 0 && y == 0 || any(neighbor < 0) || any(neighbor >= int2(frame.size)))
                continue;
            if (dot(normalRoughnessImage[neighbor].xyz, normal) < MIN_NORMAL_COSINE
                || abs(viewZImage[neighbor] / viewZ - 1) > MAX_DEPTH_DIFFERENCE)
                continue;

            float brightness = luminance(emissiveDiffuseImage[neighbor].rgb);
            secondBrightest = max(secondBrightest, min(brightest, brightness));
            brightest = max(brightest, brightness);
            alike++;
            lit += brightness > 0 ? 1 : 0;
        }
    }
    if (alike < MIN_ALIKE || lit < MIN_LIT)
        return light;
    return light * min(1, MAX_LAMP_GAIN * secondBrightest / max(luminance(light), 1e-6));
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
        uint sampleIndex = frame.frameIndex * frame.indirectRays + ray.index;
        float2 noise = spatiotemporalNoise(pixel + NOISE_OFFSET, sampleIndex);
        float3 direction = scatter(surface.normal, surface.geometricNormal, surface.foliage, noise);
        Random random = Random(pixel, sampleIndex, RANDOM_STREAM);
        RayQuery<RAY_FLAG_NONE> query;
        Bounce bounce = lightAlong(query, surface.rayOrigin(direction), direction, surface.skyLight, false, random);
        indirect = float4(bounce.radiance, bounce.distance) / frame.indirectRays;
        incoming = direction * luminance(denoisableLight(bounce.radiance)) / frame.indirectRays;
    }

    if (ray.index > 0)
    {
        float4 before = diffuseOutput[pixel];
        diffuseOutput[pixel] = float4(denoisableLight(before.rgb + indirect.rgb), before.a + indirect.a);
    }
    else
    {
        float4 emissive = frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0;
        if (frame.has(Feature::EmissiveLights) && frame.has(Feature::RadianceStyleReuse))
            emissive.rgb = withoutOutlier(pixel, emissive.rgb);
        diffuseOutput[pixel] = withEmissiveLight(indirect, emissive);
    }
    if (frame.has(Feature::SmoothRelief))
    {
        // That of emissive blocks is there already.
        bool addsUp = ray.index > 0 || frame.has(Feature::EmissiveLights);
        directionOutput[pixel] = float4(incoming + (addsUp ? directionOutput[pixel].xyz : 0), 0);
    }
}
