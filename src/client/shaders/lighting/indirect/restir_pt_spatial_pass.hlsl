// Lets each surface choose between its own path and those of its neighbours, by NVIDIA's ReSTIR PT, see
// restir_pt_paths.hlsli, and lights it with the result. Rough surfaces also mirror that. Adds the light of emissive
// blocks from the ReSTIR DI passes.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import geometry.ray_traversal;
import lighting.direct_light;
import lighting.indirect.light_path;
import lighting.indirect.restir_pt_bridge;
import lighting.neighbor_offsets;
import sky.sky;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] Texture2D<uint4> surfacePointImage;
[[vk::binding(7, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
// See gi_diffuse_pass.slang.
[[vk::binding(8, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> directionOutput;
// Has the light of emissive blocks and what gi_specular_pass.slang has found.
[[vk::binding(9, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> specularOutput;

#define class struct
#include <Rtxdi/PT/ReSTIRPTParameters.h>
[[vk::binding(10, 1)]] RWStructuredBuffer<RTXDI_PackedPTReservoir> reservoirs;

RAB_Surface RAB_GetGBufferSurface(int2 pixel, bool previousFrame)
{
    return RAB_Surface::of(surfacePointImage[pixel], false);
}

#define RTXDI_NEIGHBOR_OFFSETS_BUFFER neighborOffsets
#define RTXDI_PT_RESERVOIR_BUFFER reservoirs
#include "lighting/rtxdi_reservoirs.slang"
#include "lighting/indirect/restir_pt_paths.hlsli"
#include <Rtxdi/Utils/Checkerboard.hlsli>
#define const
#include <Rtxdi/PT/SpatialResampling.hlsli>
#undef const

static const float DEPTH_THRESHOLD = 0.1;
static const float NORMAL_THRESHOLD = 0.6;
static const uint NEIGHBORS = 1;
// As many instead for a surface that has just come into view.
static const uint NEIGHBORS_WITHOUT_PAST = 2;
static const float RADIUS_PIXELS = 32;
// Samples farther away are of the sky: a neighbour's lies not quite at MAX_DISTANCE from here.
static const float SKY_DISTANCE = MAX_DISTANCE * 0.95;

RTXDI_PTReservoir resample(uint2 pixel)
{
    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_PT_SPATIAL_RESAMPLING_RANDOM_SEED);

    RTXDI_PTSpatialResamplingParameters settings = (RTXDI_PTSpatialResamplingParameters)0;
    settings.numSpatialSamples = NEIGHBORS;
    settings.numDisocclusionBoostSamples = NEIGHBORS_WITHOUT_PAST;
    settings.maxTemporalHistory = MAX_HISTORY + 1;
    settings.samplingRadius = RADIUS_PIXELS;
    settings.normalThreshold = NORMAL_THRESHOLD;
    settings.depthThreshold = DEPTH_THRESHOLD;

    RTXDI_PTSpatialResamplingRuntimeParameters runtime = RTXDI_EmptyPTSpatialResamplingRuntimeParameters();
    runtime.pixelPosition = pixel;
    runtime.reservoirPosition = pixel;
    runtime.cameraPos = frame.eye;
    runtime.viewportSize = frame.size;

    RTXDI_RuntimeParameters frameParameters = (RTXDI_RuntimeParameters)0;
    frameParameters.neighborOffsetMask = NEIGHBOR_OFFSETS - 1;
    frameParameters.frameIndex = frame.frameIndex;
    bool pickedNeighbor = false;
    RAB_PathTracerUserData user = (RAB_PathTracerUserData)0;
    return RTXDI_PTSpatialResampling(runtime, settings, shiftSettings(), reconnectionSettings(), reservoirLayout(),
        reservoirArrays(), frameParameters, random, pickedNeighbor, user);
}

// How much brighter the sky looks than the light that surfaces reflect evenly from there, see skyLightFrom.
float3 mirroredSkyRatio(float3 direction)
{
    return reflectedSky(direction, 0, 0, 0) / max(skyLightFrom(direction) * frame.ambientIntensity, 1e-6);
}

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
        RTXDI_StorePTReservoir(RTXDI_EmptyPTReservoir(), reservoirLayout(), pixel, KEPT_RESERVOIRS);
        return;
    }

    RTXDI_PTReservoir reservoir = resample(pixel);
    RTXDI_StorePTReservoir(reservoir, reservoirLayout(), pixel, KEPT_RESERVOIRS);

    RAB_Surface surface = RAB_GetGBufferSurface(pixel, false);
    float3 toSample = reservoir.translatedWorldPosition - RAB_GetSurfaceWorldPos(surface);
    float distance = length(toSample);
    float3 direction = directionOrZero(toSample);
    // The place is that of a surface farther along the path, which starts like the one that its numbers lead to.
    if (reservoir.rcVertexLength > 2)
    {
        RTXDI_RandomSamplerState replay = RTXDI_GetRngForShading(reservoir);
        direction = reflectedRay(surface, replay).outDirection;
    }

    // The target function has the light as the surface reflects it both ways at once.
    float2 shares = reflectedShares(surface, direction);
    float3 light = reservoir.targetFunction * reservoir.weightSum
        / max(shares.x + shares.y * SPECULAR_IMPORTANCE, 1e-6);
    if (sharedSpecularShare(surface.seen.roughness) > 0)
    {
        float3 mirrored = light * shares.y;
        if (reservoir.rcVertexLength == 2 && distance > SKY_DISTANCE)
            mirrored *= mirroredSkyRatio(direction);
        specularOutput[pixel] = withEmissiveLight(float4(clampRadiance(mirrored), min(distance, MAX_DISTANCE)),
            specularOutput[pixel]);
    }

    light = clampRadiance(light * shares.x);
    diffuseOutput[pixel] = withEmissiveLight(float4(light, min(distance, MAX_DISTANCE)),
        frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0);
    if (frame.has(Feature::SmoothRelief))
    {
        // That of emissive blocks is there already.
        float3 emissive = frame.has(Feature::EmissiveLights) ? directionOutput[pixel].xyz : 0;
        directionOutput[pixel] = float4(emissive + direction * luminance(denoisableLight(light)), 0);
    }
}
