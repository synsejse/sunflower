// What the passes of NVIDIA's ReSTIR PT share, see restir_pt_bridge.slang: Lin et al., "Generalized Resampled Importance
// Sampling: Foundations of ReSTIR". For #include and not a module, as it needs the types of RTXDI's headers. The passes
// that include it are HLSL and not Slang because of these headers too.
#include <Rtxdi/PT/ReSTIRPTParameters.h>
#include <Rtxdi/Utils/RandomSamplerState.hlsli>

// The surface that the camera sees is the first. All further light comes from the radiance cache.
static const uint MAX_SURFACES = 3;
// Frames that the past may count for, 8 in the library. More of them repeat the same few bright samples, which the
// denoiser spreads to blotches.
static const uint MAX_HISTORY = 1;

struct RAB_RayPayload
{
    float distance;
};

float RAB_RayPayloadGetCommittedHitT(RAB_RayPayload payload)
{
    return payload.distance;
}

// What the sky's place is taken for.
#define RAB_DISTANT_LIGHT_DISTANCE MAX_DISTANCE

// What RTXDI lets a renderer note about a path. We need none of it.
struct RAB_PathTracerUserData
{
    uint pathType;
};

void RAB_PathTracerUserDataSetPathType(inout RAB_PathTracerUserData user, uint pathType)
{
    user.pathType = pathType;
}

// Paths find light at surfaces by themselves, so none of their samples is a light of RTXDI's.
struct RAB_LightSample
{
    uint unused;
};
typedef uint RAB_LightInfo;

RAB_LightSample RAB_EmptyLightSample()
{
    return (RAB_LightSample)0;
}

RAB_LightInfo RAB_LoadLightInfo(uint index, bool previousFrame)
{
    return 0;
}

int RAB_TranslateLightIndex(uint index, bool currentToPrevious)
{
    return -1;
}

RAB_LightSample RAB_SamplePolymorphicLight(RAB_LightInfo light, RAB_Surface surface, float2 uv)
{
    return RAB_EmptyLightSample();
}

float RAB_LightSampleSolidAnglePdf(RAB_LightSample light)
{
    return 0;
}

float3 RAB_LightSamplePosition(RAB_LightSample light)
{
    return 0;
}

float3 RAB_LightSampleRadiance(RAB_LightSample light)
{
    return 0;
}

bool RAB_GetConservativeVisibility(RAB_Surface surface, RAB_LightSample light)
{
    return false;
}

float3 RAB_GetReflectedBsdfRadianceForSurface(float3 position, float3 radiance, RAB_Surface surface)
{
    return 0;
}

float RAB_GetMISWeightForNEE(uint index, RAB_LightSample light, float3 direction, float lightPdf, float scatterPdf)
{
    return 0;
}

// The denoiser gets by with what the reservoir says.
#define RAB_LastBounceDenoiserCallback(position, surface, user)
#define RAB_ReconnectionDenoiserCallback(reservoir, surface, user)

// RTXDI wraps its two kinds of paths in a template, which Slang can't read. This stands in for that file: the paths
// themselves, and the few functions that the template adds to them.
#define RTXDI_PT_PATH_TRACING_CONTEXT_HLSLI
#define RTXDI_PATHTRACER_USE_REORDERING 0
// Slang can't call a method of a constant, as this file does, unless the method says that it changes nothing.
#define const
#include <Rtxdi/PT/PathReconnectibility.hlsli>
#undef const
#include <Rtxdi/PT/InitialSamplingPathTracerContext.hlsli>
#include <Rtxdi/PT/HybridShiftPathTracerContext.hlsli>

interface IPathTracerContext
{
    // Init leaves some of it as it is.
    static This zero();
    [mutating]
    void Init(RTXDI_PathTracerContextParameters parameters, RAB_Surface surface,
              inout RTXDI_PathTracerRandomContext random);
}

typealias RTXDI_PathTracerContext<T> = T;
extension RTXDI_HybridShiftPathTracerContext : IPathTracerContext
{
    static RTXDI_HybridShiftPathTracerContext zero() { return (RTXDI_HybridShiftPathTracerContext)0; }
}
extension RTXDI_InitialSamplingPathTracerContext : IPathTracerContext
{
    static RTXDI_InitialSamplingPathTracerContext zero() { return (RTXDI_InitialSamplingPathTracerContext)0; }
    float GetRunningWeightSum() { return runningWeightSum; }
    float GetSelectedPartialJacobian() { return selectedPartialJacobian; }
    uint GetSelectedPathLength() { return selectedPathLength; }
    RAB_Surface GetSelectedRcSurface() { return selectedRcSurface; }
    uint GetSelectedRcVertexLength() { return selectedRcVertexLength; }
    float GetSelectedRcWiPdf() { return selectedRcWiPdf; }
}

T RTXDI_InitializePathTracerContext<T : IPathTracerContext>(RTXDI_PathTracerContextParameters parameters,
    RAB_Surface surface, inout RTXDI_PathTracerRandomContext random)
{
    T path = T.zero();
    path.Init(parameters, surface, random);
    return path;
}

// RTXDI draws two normally distributed numbers from a path's random numbers before the first ray.
static const uint FIRST_RAY_INDEX = 5;

// A seed from which the denoiser's kind of noise can be made again for the first ray, or else pixels would get the white
// noise of RTXDI. `seed` is RTXDI's own.
uint replaySeed(uint2 pixel, uint ray, uint seed)
{
    uint2 place = (pixel + INDIRECT_NOISE_OFFSET) % 64;
    uint sampleIndex = frame.frameIndex * frame.indirectRays + ray;
    return place.x | place.y << 6 | sampleIndex % 64 << 12 | RTXDI_JenkinsHash(seed) >> 18 << 18;
}

float2 replayNoise(uint seed)
{
    return spatiotemporalNoise(uint2(seed & 63, seed >> 6 & 63), seed >> 12 & 63);
}

RTXDI_BrdfRaySample reflectedRay(RAB_Surface surface, inout RTXDI_RandomSamplerState random)
{
    float lobe = RTXDI_GetNextRandom(random);
    bool isFirst = random.index == FIRST_RAY_INDEX + 1;
    float x = RTXDI_GetNextRandom(random);
    float y = RTXDI_GetNextRandom(random);
    if (isFirst)
    {
        float2 noise = replayNoise(random.seed);
        x = noise.x;
        y = noise.y;
    }
    RTXDI_BrdfRaySample ray = RTXDI_EmptyBrdfRaySample();
    ray.outDirection = reflectedDirection(surface, lobe, float2(x, y));
    ray.outPdf = RAB_SurfaceEvaluateBrdfPdf(surface, ray.outDirection);
    ray.brdfTimesNoL = bsdfTimesCosine(surface, ray.outDirection);
    return ray;
}

// RTXDI would follow a path again here if it leads over a surface that is too smooth or too close for its neighbours to
// join it there. That costs 1.3 to 2 ms at 1331x749 on an RX 9060 XT, and the picture isn't any calmer, so such a path
// stays with the pixel that has found it.
void RAB_PathTrace(inout RTXDI_HybridShiftPathTracerContext path, inout RTXDI_PathTracerRandomContext random,
                   inout RAB_PathTracerUserData user)
{
}

// The defaults of the library, like all settings of these passes whose comment says nothing else.
RTXDI_PTReconnectionParameters reconnectionSettings()
{
    RTXDI_PTReconnectionParameters settings = (RTXDI_PTReconnectionParameters)0;
    settings.minConnectionFootprint = 0.02;
    settings.minConnectionFootprintSigma = 0.2;
    settings.minPdfRoughness = 0.1;
    settings.minPdfRoughnessSigma = 0.01;
    settings.reconnectionMode = RTXDI_RESTIRPT_RECONNECTION_MODE_FOOTPRINT;
    return settings;
}

RTXDI_PTHybridShiftPerFrameParameters shiftSettings()
{
    RTXDI_PTHybridShiftPerFrameParameters settings = (RTXDI_PTHybridShiftPerFrameParameters)0;
    settings.maxBounceDepth = MAX_SURFACES;
    settings.maxRcVertexLength = MAX_SURFACES + 1;
    return settings;
}

RTXDI_PTBufferIndices reservoirArrays()
{
    RTXDI_PTBufferIndices arrays = (RTXDI_PTBufferIndices)0;
    arrays.initialPathTracerOutputBufferIndex = FOUND_RESERVOIRS;
    arrays.temporalResamplingInputBufferIndex = KEPT_RESERVOIRS;
    arrays.temporalResamplingOutputBufferIndex = FOUND_RESERVOIRS;
    arrays.spatialResamplingInputBufferIndex = FOUND_RESERVOIRS;
    arrays.spatialResamplingOutputBufferIndex = KEPT_RESERVOIRS;
    return arrays;
}
