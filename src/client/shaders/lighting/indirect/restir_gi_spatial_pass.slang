// Lets each surface choose between its own indirect light and that of two neighbours, by NVIDIA's RTXDI with the
// settings of its sample, and lights it with the result if a ray finds nothing in between. A sample that turns out to
// be hidden here leaves the surface dark for this frame, so corners and tall grass get a little darker: only a ray to
// each neighbour could tell beforehand. Rough surfaces also mirror that result. Adds the light of emissive blocks from
// the ReSTIR DI passes.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.direct_light;
import lighting.emissive.lamp_outliers;
import lighting.indirect.light_path;
import lighting.rtxdi_bridge;
import material.brdf;
import sky.sky;
#include <Rtxdi/GI/ReSTIRGIParameters.h>

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<uint4> surfacePointImage;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
// See gi_diffuse_pass.slang.
[[vk::binding(8, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> directionOutput;
// Has the light of emissive blocks and what gi_specular_pass.slang has found.
[[vk::binding(9, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;
[[vk::binding(10, 1)]] RWStructuredBuffer<RTXDI_PackedGIReservoir> reservoirs;

RAB_Surface RAB_GetGBufferSurface(int2 pixel, bool previousFrame)
{
    return RAB_Surface(surfacePointImage[pixel]);
}

#define RTXDI_NEIGHBOR_OFFSETS_BUFFER neighborOffsets
#define RTXDI_GI_RESERVOIR_BUFFER reservoirs
#define RTXDI_GI_ALLOWED_BIAS_CORRECTION RTXDI_BIAS_CORRECTION_BASIC
#include "lighting/rtxdi_reservoirs.slang"
#include <Rtxdi/GI/SpatialResampling.hlsli>

static const float DEPTH_THRESHOLD = 0.1;
static const float NORMAL_THRESHOLD = 0.6;
static const uint NEIGHBORS = 2;
static const float RADIUS_PIXELS = 32;
// How much of the way to a sample's light is left out of the ray to it, so that it doesn't end on the light itself.
static const float SHORTENED_BY = 1e-3;
// Samples farther away are of the sky: a neighbour's lies not quite at MAX_DISTANCE from here.
static const float SKY_DISTANCE = MAX_DISTANCE * 0.95;

RTXDI_GIReservoir resample(uint2 pixel)
{
    RTXDI_ReservoirBufferParameters layout = reservoirLayout();
    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_GI_SPATIAL_RESAMPLING_RANDOM_SEED);

    RTXDI_GISpatialResamplingParameters settings = {};
    settings.depthThreshold = DEPTH_THRESHOLD;
    settings.normalThreshold = NORMAL_THRESHOLD;
    settings.numSamples = NEIGHBORS;
    settings.samplingRadius = RADIUS_PIXELS;
    settings.biasCorrectionMode = RTXDI_BIAS_CORRECTION_BASIC;

    RTXDI_RuntimeParameters runtime = {};
    runtime.neighborOffsetMask = NEIGHBOR_OFFSETS - 1;
    runtime.frameIndex = frame.frameIndex;
    RTXDI_GIReservoir own = RTXDI_LoadGIReservoir(layout, pixel, FOUND_RESERVOIRS);
    return RTXDI_GISpatialResampling(pixel, RAB_Surface(surfacePointImage[pixel]), FOUND_RESERVOIRS, own, random,
        runtime, layout, settings);
}

// How much brighter the sky looks than the light that surfaces reflect evenly from there, see skyLightFrom.
float3 mirroredSkyRatio(float3 direction)
{
    return reflectedSky(direction, 0, 0) / max(skyLightFrom(direction) * frame.ambientIntensity, 1e-6);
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
        RTXDI_StoreGIReservoir(RTXDI_EmptyGIReservoir(), reservoirLayout(), pixel, KEPT_RESERVOIRS);
        return;
    }

    RTXDI_GIReservoir reservoir = resample(pixel);
    RTXDI_StoreGIReservoir(reservoir, reservoirLayout(), pixel, KEPT_RESERVOIRS);

    VisibleSurface surface = loadVisibleSurface(pixel);
    float distance = length(reservoir.position - surface.position);
    float3 direction = (reservoir.position - surface.position) / max(distance, 1e-3);
    float3 light = reservoir.radiance / PI * reservoir.weightSum;
    RayQuery<RAY_FLAG_NONE> query;
    if (any(light > 0) && isOccluded(query, surface.rayOrigin(direction), direction, distance * (1 - SHORTENED_BY),
        MASK_OPAQUE))
        light = 0;

    float specularShare = sharedSpecularShare(surface.roughness);
    if (specularShare > 0)
    {
        float3 mirrored = light * specularShare
            * specularResponse(surface.normal, surface.view, direction, surface.roughness);
        if (distance > SKY_DISTANCE)
            mirrored *= mirroredSkyRatio(direction);
        specularOutput[pixel] = withEmissiveLight(float4(clampRadiance(mirrored), min(distance, MAX_DISTANCE)),
            specularOutput[pixel]);
    }

    light = clampRadiance(light * saturate(dot(surface.normal, direction)));
    diffuseOutput[pixel] = withEmissiveLight(float4(light, min(distance, MAX_DISTANCE)),
        emissiveLightAt(emissiveDiffuseImage, pixel));
    if (frame.has(Feature::SmoothRelief))
    {
        // That of emissive blocks is there already.
        float3 emissive = frame.has(Feature::EmissiveLights) ? directionOutput[pixel].xyz : 0;
        directionOutput[pixel] = float4(emissive + direction * luminance(denoisableLight(light)), 0);
    }
}
