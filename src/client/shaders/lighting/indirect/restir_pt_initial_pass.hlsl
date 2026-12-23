// Follows one path for the light that a surface reflects, and keeps where it found that as a sample for ReSTIR PT, see
// restir_pt_paths.hlsli. Runs once for each of frame.indirectRays.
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

// Two seeds of RTXDI's passes lie this far apart, so that no ray repeats the random numbers of another pass.
static const uint RAY_SEED_STEP = 32;

struct RayIndex
{
    // The first one starts the reservoir, all others compete with what it holds.
    uint value;
};
[[vk::push_constant]] ConstantBuffer<RayIndex> rayIndex;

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
        SceneHit hit = trace(query, origin, direction, MASK_OPAQUE, footprint);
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
        FoundLight found = vertex.diffuseLight(query, hit.distance, lightRandom);
        if (path.ShouldSampleEmissiveSurfaces())
        {
            float3 light = clampRadiance(throughHaze(found.light, direction, hit.distance));
            path.RecordEmissiveLightSample(light, surface, random.initialRandomSamplerState);
        }
        if (found.isAll)
            return;
        path.IncreaseBounceDepth();
    }
}

#include <Rtxdi/PT/InitialSampling.hlsli>

RTXDI_PTReservoir findLight(uint2 pixel, RAB_Surface surface)
{
    uint seedOffset = rayIndex.value * RAY_SEED_STEP;
    RTXDI_PathTracerRandomContext random = RTXDI_InitializePathTracerRandomContext(pixel, frame.frameIndex,
        RTXDI_PT_GENERATE_INITIAL_SAMPLES_RANDOM_SEED + seedOffset,
        RTXDI_PT_GENERATE_INITIAL_SAMPLES_REPLAY_RANDOM_SEED + seedOffset);
    random.replayRandomSamplerState.seed =
        replaySeed(pixel, rayIndex.value, random.replayRandomSamplerState.seed);

    RTXDI_PTInitialSamplingParameters settings = (RTXDI_PTInitialSamplingParameters)0;
    settings.numInitialSamples = 1;
    settings.maxBounceDepth = MAX_SURFACES;
    settings.maxRcVertexLength = MAX_SURFACES + 1;
    RTXDI_PTInitialSamplingRuntimeParameters runtime = RTXDI_EmptyPTInitialSamplingRuntimeParameters();
    runtime.cameraPos = frame.eye;
    RAB_PathTracerUserData user = (RAB_PathTracerUserData)0;
    RTXDI_PTReservoir found = GenerateInitialSamples(settings, runtime, reconnectionSettings(), random, surface, user);
    if (rayIndex.value == 0)
        return found;

    // One of two samples, more likely the one that brings more light.
    RTXDI_PTReservoir before = RTXDI_LoadPTReservoir(reservoirLayout(), pixel, FOUND_RESERVOIRS);
    before.M = rayIndex.value;
    RTXDI_PTReservoir picked = RTXDI_EmptyPTReservoir();
    RTXDI_CombinePTReservoirs(picked, before, 0.5, before.targetFunction);
    RTXDI_CombinePTReservoirs(picked, found, RTXDI_GetNextRandom(random.initialRandomSamplerState),
        found.targetFunction);
    RTXDI_FinalizePTResampling(picked, 1, picked.M * RTXDI_Luminance(picked.targetFunction));
    // All paths of a frame together count as one sample, so that the past fades at the same pace.
    picked.M = 1;
    return picked;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    // restir_di_temporal_pass.slang has done it otherwise.
    bool keepsSurface = rayIndex.value == 0 && !frame.has(Feature::EmissiveLights);
    if (!isLit(albedoImage[pixel].a))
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
