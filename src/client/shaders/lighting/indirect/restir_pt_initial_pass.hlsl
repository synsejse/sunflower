// Follows one path for the light that a surface reflects, and keeps where it found that as a sample for ReSTIR PT, see
// restir_pt_paths.hlsli.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import common.surface_point;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import lighting.indirect.light_path;
import lighting.indirect.restir_pt_bridge;
import lighting.surface_lighting;

[[vk::binding(5, 1)]] [[vk::image_format("rgba32ui")]] RWTexture2D<uint4> surfacePointOutput;

#define class struct
#include <Rtxdi/PT/ReSTIRPTParameters.h>
[[vk::binding(6, 1)]] RWStructuredBuffer<RTXDI_PackedPTReservoir> reservoirs;
#define RTXDI_PT_RESERVOIR_BUFFER reservoirs
#include "lighting/rtxdi_reservoirs.slang"
#include "lighting/indirect/restir_pt_paths.hlsli"

// Of the light of a path at one surface.
static const uint RANDOM_STREAM = 6;

// Follows a path from its last surface to where it ends.
void RAB_PathTrace(inout RTXDI_InitialSamplingPathTracerContext path, inout RTXDI_PathTracerRandomContext random,
                   inout RAB_PathTracerUserData user)
{
    while (path.GetBounceDepth() <= path.GetMaxPathBounce())
    {
        path.BeginPathState();
        RAB_Surface surface = path.GetIntersectionSurface();
        path.SetBrdfRaySample(reflectedRay(surface, random.replayRandomSamplerState));
        if (!path.ValidContinuationRayBrdfOverPdf())
            return;

        path.MultiplyPathThroughput(path.GetContinuationRayBrdfOverPdf());
        float3 direction = path.GetBrdfRaySample().outDirection;
        float3 origin = surface.seen.rayOrigin(direction);
        RayDesc ray = { origin, 0, direction, MAX_DISTANCE };
        path.SetContinuationRay(ray);
        if (!path.AnalyzePathReconnectibilityBeforeTrace())
            return;

        RayFootprint footprint = RayFootprint.cone(direction, DIFFUSE_SPREAD);
        SceneHit hit = trace(query, origin, direction, MASK_INDIRECT, footprint);
        RAB_RayPayload payload = { hit.distance };
        path.SetTraceResult(payload);
        if (!hit.exists())
        {
            path.RecordPathRadianceMiss(random.initialRandomSamplerState);
            float3 sky = skyLightAlong(query, origin, direction, surface.seen.skyLight);
            path.RecordEnvironmentMapLightSample(clampRadiance(sky), surface, random.initialRandomSamplerState);
            return;
        }

        PathVertex vertex = PathVertex(hit, direction, footprint, 0);
        path.RecordPathIntersection(RAB_Surface::of(vertex, direction, hit.distance));
        if (path.IsPathTerminated())
            return;

        RTXDI_RandomSamplerState replay = random.replayRandomSamplerState;
        Random lightRandom = Random(uint2(replay.seed, replay.index), 0, RANDOM_STREAM);
        float3 sent = vertex.glow;
        if (any(vertex.albedo > 0))
            sent += vertex.albedo * vertex.directLight(query, lightRandom);
        if (path.ShouldSampleEmissiveSurfaces())
        {
            float3 light = clampRadiance(throughHaze(sent, direction, hit.distance));
            path.RecordEmissiveLightSample(light, surface, random.initialRandomSamplerState);
        }
        if (all(vertex.albedo == 0))
            return;
        path.IncreaseBounceDepth();
    }
}

#include <Rtxdi/PT/InitialSampling.hlsli>

RTXDI_PTReservoir findLight(uint2 pixel, RAB_Surface surface)
{
    RTXDI_PathTracerRandomContext random = RTXDI_InitializePathTracerRandomContext(pixel, frame.frameIndex,
        RTXDI_PT_GENERATE_INITIAL_SAMPLES_RANDOM_SEED, RTXDI_PT_GENERATE_INITIAL_SAMPLES_REPLAY_RANDOM_SEED);
    random.replayRandomSamplerState.seed = replaySeed(pixel, random.replayRandomSamplerState.seed);

    RTXDI_PTInitialSamplingParameters settings = (RTXDI_PTInitialSamplingParameters)0;
    settings.numInitialSamples = 1;
    settings.maxBounceDepth = maxSurfaces();
    settings.maxRcVertexLength = maxSurfaces() + 1;
    RTXDI_PTInitialSamplingRuntimeParameters runtime = RTXDI_EmptyPTInitialSamplingRuntimeParameters();
    runtime.cameraPos = frame.eye;
    RAB_PathTracerUserData user = (RAB_PathTracerUserData)0;
    return GenerateInitialSamples(settings, runtime, reconnectionSettings(), random, surface, user);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    // restir_di_temporal_pass.slang has done it otherwise.
    bool keepsSurface = !frame.has(Feature::EmissiveLights);
    if (!reflectsLamps(albedoImage[pixel].a))
    {
        if (keepsSurface)
            surfacePointOutput[pixel] = NO_SURFACE_POINT;
        RTXDI_StorePTReservoir(RTXDI_EmptyPTReservoir(), reservoirLayout(), pixel, FOUND_RESERVOIRS);
        return;
    }

    VisibleSurface surface = loadVisibleSurface(pixel);
    if (keepsSurface)
        surfacePointOutput[pixel] = packSurfacePoint(surface);
    RTXDI_StorePTReservoir(findLight(pixel, RAB_Surface::of(surface)), reservoirLayout(), pixel, FOUND_RESERVOIRS);
}
