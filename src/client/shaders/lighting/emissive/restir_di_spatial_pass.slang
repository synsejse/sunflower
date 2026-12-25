// Lets each surface choose between its own emitter and those of a few neighbours, by NVIDIA's RTXDI, and lights it with
// the result. A long exposure only takes its own: lights that are hidden from neighbours would count for too little.
import common.color;
import common.frame;
import common.gbuffer_surface;
import lighting.direct_light;
import lighting.emissive.light_grid;
import lighting.emissive.light_sample;
import lighting.emissive.restir_di_bridge;
import lighting.neighbor_offsets;
#include <Rtxdi/DI/ReSTIRDIParameters.h>

[[vk::binding(5, 1)]] Texture2D<uint4> surfacePointImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> emissiveDiffuseOutput;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> emissiveSpecularOutput;
// What lit one pixel of every square, for light_change_pass.slang.
[[vk::binding(8, 1)]] [[vk::image_format("rgba32ui")]] RWTexture2D<uint4> lightSampleOutput;
// For gi_diffuse_pass.slang, see relief_light.slang. Only valid with Feature.SmoothRelief.
[[vk::binding(9, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> directionOutput;
[[vk::binding(10, 1)]] RWStructuredBuffer<RTXDI_PackedDIReservoir> reservoirs;

RAB_Surface RAB_GetGBufferSurface(int2 pixel, bool previousFrame)
{
    return RAB_Surface(surfacePointImage[pixel]);
}

#define RTXDI_NEIGHBOR_OFFSETS_BUFFER neighborOffsets
#define RTXDI_LIGHT_RESERVOIR_BUFFER reservoirs
#define RTXDI_ALLOWED_BIAS_CORRECTION RTXDI_BIAS_CORRECTION_PAIRWISE
#include "lighting/rtxdi_reservoirs.slang"
#include <Rtxdi/DI/SpatialResampling.hlsli>

static const float DEPTH_THRESHOLD = 0.1;
static const float NORMAL_THRESHOLD = 0.5;
static const uint NEIGHBORS = 2;
static const float RADIUS_PIXELS = 32;

RTXDI_DIReservoir resample(uint2 pixel, VisibleSurface surface)
{
    RTXDI_ReservoirBufferParameters layout = reservoirLayout();
    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_DI_SPATIAL_RESAMPLING_RANDOM_SEED);

    RTXDI_DISpatialResamplingParameters settings = {};
    settings.numSamples = NEIGHBORS;
    settings.samplingRadius = RADIUS_PIXELS;
    settings.biasCorrectionMode = RTXDI_BIAS_CORRECTION_PAIRWISE;
    settings.depthThreshold = DEPTH_THRESHOLD;
    settings.normalThreshold = NORMAL_THRESHOLD;
    settings.neighborOffsetSamplingMode = RTXDI_DI_NEIGHBOR_OFFSET_SAMPLING_MODE_LOW_DISCREPANCY;

    RTXDI_RuntimeParameters runtime = {};
    runtime.neighborOffsetMask = NEIGHBOR_OFFSETS - 1;
    runtime.frameIndex = frame.frameIndex;
    RTXDI_DIReservoir own = RTXDI_LoadDIReservoir(layout, pixel, FOUND_RESERVOIRS);
    RAB_LightSample sample = RAB_EmptyLightSample();
    return RTXDI_DISpatialResampling(
        pixel, RAB_Surface(surface), own, random, runtime, layout, FOUND_RESERVOIRS, settings, sample);
}

struct Shading
{
    // Light and the distance to where it comes from.
    float4 diffuse;
    float4 specular;
    float3 direction;
    LightSample picked;

    __init()
    {
        diffuse = 0;
        specular = 0;
        direction = 0;
        picked = LightSample.none();
    }
};

// Light of the emitter that a reservoir holds. Empties the reservoir if something is in the way: lights that turn out
// to be hidden must not spread to other pixels and frames.
Shading shade(VisibleSurface surface, inout RTXDI_DIReservoir reservoir)
{
    Shading shading = Shading();
    uint key = RTXDI_GetDIReservoirLightIndex(reservoir);
    float2 noise = RTXDI_GetDIReservoirSampleUV(reservoir);
    float weight = RTXDI_GetDIReservoirInvPdf(reservoir) * lightGridCoverage(surface.position);
    Emitter emitter;
    if (weight <= 0 || !emitterOf(key, emitter))
        return shading;

    float3 point = emitter.samplePoint(noise);
    RayQuery<RAY_FLAG_NONE> query;
    float3 tint = emitterTint(query, surface.rayOrigin(point - surface.position), key, emitter, point);
    RTXDI_StoreVisibilityInDIReservoir(reservoir, tint, true);
    // A hidden emitter counts: it may come out.
    shading.picked = { key, noise, weight, arrivingLight(emitter, surface.position, point, tint, weight) };
    if (all(tint <= 0))
        return shading;

    DirectLight light = directLight(surface, directSpecularShare(surface.roughness), emitter, point);
    float distance = length(point - surface.position);
    shading.direction = (point - surface.position) / max(distance, 1e-3);
    shading.diffuse = float4(light.diffuse * tint * weight, distance);
    shading.specular = float4(light.specular * tint * weight, distance);
    return shading;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    RTXDI_DIReservoir reservoir = RTXDI_EmptyDIReservoir();
    Shading shading = Shading();
    if (reflectsLamps(albedoImage[pixel].a))
    {
        VisibleSurface surface = loadVisibleSurface(pixel);
        reservoir = frame.has(Feature::LongExposure)
            ? RTXDI_LoadDIReservoir(reservoirLayout(), pixel, FOUND_RESERVOIRS) : resample(pixel, surface);
        shading = shade(surface, reservoir);
    }
    RTXDI_StoreDIReservoir(reservoir, reservoirLayout(), pixel, KEPT_RESERVOIRS);

    emissiveDiffuseOutput[pixel] = shading.diffuse;
    emissiveSpecularOutput[pixel] = shading.specular;
    if (frame.has(Feature::SmoothRelief))
        directionOutput[pixel] = float4(shading.direction * luminance(denoisableLight(shading.diffuse.rgb)), 0);

    uint2 square = pixel / SAMPLE_SPACING;
    if (all(pixel == sampledPixel(square, frame.frameIndex)))
        lightSampleOutput[square] = shading.picked.pack();
}
