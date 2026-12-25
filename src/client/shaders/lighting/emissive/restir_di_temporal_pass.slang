// Picks an emitter for each surface: first one of a few random ones by how much light it would give, then, by NVIDIA's
// RTXDI, either that or what this surface had last frame. Many frames thus share the work of finding the lights that
// matter. "Spatiotemporal reservoir resampling for real-time ray tracing with dynamic direct lighting", Bitterli et al.
import common.frame;
import common.gbuffer_surface;
import common.noise;
import common.surface_point;
import lighting.direct_light;
import lighting.emissive.light_candidates;
import lighting.emissive.light_grid;
import lighting.emissive.restir_di_bridge;
import lighting.reservoir_history;
#include <Rtxdi/DI/ReSTIRDIParameters.h>

[[vk::binding(5, 1)]] Texture2D<uint4> prevSurfacePointImage;
// Last frame's, see lightConfidence.
[[vk::binding(6, 1)]] Texture2D<float> prevLightConfidence;
[[vk::binding(7, 1)]] [[vk::image_format("rgba32ui")]] RWTexture2D<uint4> surfacePointOutput;
[[vk::binding(8, 1)]] RWStructuredBuffer<RTXDI_PackedDIReservoir> reservoirs;

RAB_Surface RAB_GetGBufferSurface(int2 pixel, bool previousFrame)
{
    if (!frame.has(Kept::DiReservoirs) || any(pixel < 0) || any(pixel >= int2(frame.size)))
        return RAB_EmptySurface();
    return RAB_Surface.ofLastFrame(prevSurfacePointImage[pixel]);
}

#define RTXDI_LIGHT_RESERVOIR_BUFFER reservoirs
#define RTXDI_ALLOWED_BIAS_CORRECTION RTXDI_BIAS_CORRECTION_BASIC
#define RTXDI_ENABLE_BOILING_FILTER
#define RTXDI_BOILING_FILTER_GROUP_SIZE 8
#include "lighting/rtxdi_reservoirs.slang"
#include <Rtxdi/DI/BoilingFilter.hlsli>
#include <Rtxdi/DI/TemporalResampling.hlsli>

static const uint RANDOM_STREAM = 0;
static const uint CANDIDATES = 8;
// For a long exposure, where no neighbour or past frame helps to find the lights that matter.
static const uint LONG_EXPOSURE_CANDIDATES = 32;
static const uint ENTITY_CANDIDATES = 4;
static const float DEPTH_THRESHOLD = 0.1;
static const float NORMAL_THRESHOLD = 0.5;
// Frames that the past may count for. With 20, as in the sample, surfaces beside lamps get darker than without a past.
static const uint MAX_HISTORY = 1;
// How little brighter than its surroundings a sample may be before it is dropped, up to 1.
static const float BOILING_FILTER_STRENGTH = 0.2;

struct PixelTarget : ILightTarget
{
    VisibleSurface surface;
    float highlightShare;

    property float3 position
    {
        get { return surface.position; }
    }

    property bool takesHeldLight
    {
        get { return true; }
    }

    float importanceOf(Emitter emitter, float3 point)
    {
        return importance(surface, highlightShare, emitter, point);
    }
};

// The best of this frame's candidates. All of them count as one sample.
RTXDI_DIReservoir findEmitter(uint2 pixel, VisibleSurface surface)
{
    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    PixelTarget target = { surface, directSpecularShare(surface.roughness) };
    uint candidates = frame.has(Feature::LongExposure) ? LONG_EXPOSURE_CANDIDATES : CANDIDATES;
    Selection drawn = drawEmitters(target, candidates, ENTITY_CANDIDATES, random);

    RTXDI_DIReservoir found = RTXDI_EmptyDIReservoir();
    RTXDI_StreamSample(found, drawn.key, drawn.point, 0.5, drawn.importance, drawn.weight());
    RTXDI_FinalizeResampling(found, 1, 1);

    // Lights that turn out to be hidden must not spread to other pixels and frames.
    Emitter emitter;
    if (RTXDI_IsValidDIReservoir(found) && emitterOf(drawn.key, emitter))
    {
        RayQuery<RAY_FLAG_NONE> query;
        float3 point = emitter.samplePoint(drawn.point);
        bool isHidden = isShaded(query, surface.rayOrigin(point - surface.position), drawn.key, emitter, point);
        RTXDI_StoreVisibilityInDIReservoir(found, isHidden ? 0 : 1, true);
    }
    return found;
}

RTXDI_DIReservoir resample(uint2 pixel)
{
    if (!reflectsLamps(albedoImage[pixel].a))
    {
        surfacePointOutput[pixel] = NO_SURFACE_POINT;
        return RTXDI_EmptyDIReservoir();
    }

    VisibleSurface surface = loadVisibleSurface(pixel);
    surfacePointOutput[pixel] = packSurfacePoint(surface);

    float4 motion = motionVectorImage[pixel];
    float confidence = lightConfidence(prevLightConfidence, pixelAt(pixelUv(pixel) + motion.xy));

    RTXDI_DITemporalResamplingParameters settings = {};
    settings.maxHistoryLength = uint(round(MAX_HISTORY * confidence));
    settings.biasCorrectionMode = RTXDI_BIAS_CORRECTION_BASIC;
    settings.depthThreshold = DEPTH_THRESHOLD;
    settings.normalThreshold = NORMAL_THRESHOLD;
    // On in the sample. Four times as many picks turn out to be hidden with it, which show as dark specks.
    settings.enablePermutationSampling = 0;
    settings.enableFallbackSampling = 1;

    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_DI_TEMPORAL_RESAMPLING_RANDOM_SEED);
    RTXDI_RuntimeParameters runtime = {};
    runtime.frameIndex = frame.frameIndex;
    // Its depth grows away from the camera, ours is negative there.
    float3 pixelMotion = float3(motion.xy * frame.size, -motion.z);
    int2 prevPixel;
    RAB_LightSample sample = RAB_EmptyLightSample();
    return RTXDI_DITemporalResampling(pixel, RAB_Surface(surface), findEmitter(pixel, surface), random, runtime,
        reservoirLayout(), pixelMotion, KEPT_RESERVOIRS, settings, prevPixel, sample);
}

[shader("compute")]
[numthreads(RTXDI_BOILING_FILTER_GROUP_SIZE, RTXDI_BOILING_FILTER_GROUP_SIZE, 1)]
void main(uint2 pixel : SV_DispatchThreadID, uint2 pixelInGroup : SV_GroupThreadID)
{
    // The filter compares all threads of a group, so those beyond the picture take part too.
    bool isInPicture = all(pixel < frame.size);
    RTXDI_DIReservoir reservoir = RTXDI_EmptyDIReservoir();
    if (isInPicture)
        reservoir = resample(pixel);
    // Dropping what is bright darkens the average, which only the denoiser is worth.
    if (!frame.has(Feature::LongExposure) && hasBoilingFilter())
        RTXDI_BoilingFilter(pixelInGroup, BOILING_FILTER_STRENGTH, reservoir);
    if (isInPicture)
        RTXDI_StoreDIReservoir(reservoir, reservoirLayout(), pixel, FOUND_RESERVOIRS);
}
