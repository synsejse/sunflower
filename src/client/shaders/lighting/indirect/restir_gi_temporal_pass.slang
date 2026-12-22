// Lets each surface choose between the indirect light that this frame has found for it and what it had kept from the
// frames before, by NVIDIA's RTXDI. The settings are those of its sample unless a comment says why not. Traces nothing.
import common.frame;
import lighting.reservoir_history;
import lighting.rtxdi_bridge;
#include <Rtxdi/GI/ReSTIRGIParameters.h>

[[vk::binding(0, 1)]] Texture2D<float4> motionVectorImage;
[[vk::binding(1, 1)]] Texture2D<uint4> surfacePointImage;
[[vk::binding(2, 1)]] Texture2D<uint4> prevSurfacePointImage;
// Last frame's, see lightConfidence.
[[vk::binding(3, 1)]] Texture2D<float> prevLightConfidence;
[[vk::binding(4, 1)]] RWStructuredBuffer<RTXDI_PackedGIReservoir> reservoirs;

RAB_Surface RAB_GetGBufferSurface(int2 pixel, bool previousFrame)
{
    if (!frame.has(Kept::GiReservoirs) || any(pixel < 0) || any(pixel >= int2(frame.size)))
        return RAB_EmptySurface();
    return RAB_Surface.ofLastFrame(prevSurfacePointImage[pixel]);
}

// What last frame has kept lies where the camera was then.
struct MovedReservoirs
{
    __subscript(uint index) -> RTXDI_PackedGIReservoir
    {
        get
        {
            RTXDI_PackedGIReservoir reservoir = reservoirs[index];
            if (index >= reservoirLayout().reservoirArrayPitch * KEPT_RESERVOIRS)
                reservoir.position -= frame.cameraDelta;
            return reservoir;
        }
        set
        {
            reservoirs[index] = newValue;
        }
    }
};
static MovedReservoirs movedReservoirs;

#define RTXDI_GI_RESERVOIR_BUFFER movedReservoirs
#define RTXDI_GI_ALLOWED_BIAS_CORRECTION RTXDI_BIAS_CORRECTION_BASIC
#define RTXDI_ENABLE_BOILING_FILTER
#define RTXDI_BOILING_FILTER_GROUP_SIZE 8
#include "lighting/indirect/gi_reservoirs.slang"
#include <Rtxdi/GI/BoilingFilter.hlsli>
#include <Rtxdi/GI/TemporalResampling.hlsli>

static const float DEPTH_THRESHOLD = 0.1;
static const float NORMAL_THRESHOLD = 0.6;
// Frames that the past may count for. With the sample's 8, a sample stays for so long that the denoiser takes it for
// the light itself, and the picture flickers more than without any reuse.
static const uint MAX_HISTORY = 3;
// Frames that a sample may live on for.
static const float MAX_AGE = 30;
// How little brighter than its surroundings a sample may be before it is dropped, up to 1.
static const float BOILING_FILTER_STRENGTH = 0.2;

RTXDI_GIReservoir resample(uint2 pixel)
{
    RTXDI_ReservoirBufferParameters layout = reservoirLayout();
    RAB_Surface surface = RAB_Surface(surfacePointImage[pixel]);
    if (!RAB_IsSurfaceValid(surface))
        return RTXDI_EmptyGIReservoir();

    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_GI_TEMPORAL_RESAMPLING_RANDOM_SEED);
    float4 motion = motionVectorImage[pixel];
    float2 prevUv = pixelUv(pixel) + motion.xy;
    float confidence = lightConfidence(prevLightConfidence, pixelAt(prevUv));

    RTXDI_GITemporalResamplingParameters settings;
    settings.depthThreshold = DEPTH_THRESHOLD;
    settings.normalThreshold = NORMAL_THRESHOLD;
    settings.maxHistoryLength = uint(round(MAX_HISTORY * confidence));
    settings.enableFallbackSampling = 1;
    settings.biasCorrectionMode = RTXDI_BIAS_CORRECTION_BASIC;
    // Different for each pixel, so that samples of the same frame don't all go at once.
    settings.maxReservoirAge = uint(MAX_AGE * (0.5 + 0.5 * RTXDI_GetNextRandom(random)));
    // Swaps pixels with their neighbours, off in the sample. It keeps them from having the same sample as last frame,
    // and with it equal ones from sticking together in motion.
    settings.enablePermutationSampling = 1;
    settings.uniformRandomNumber = RTXDI_JenkinsHash(frame.frameIndex);

    RTXDI_RuntimeParameters runtime = {};
    runtime.frameIndex = frame.frameIndex;
    // Its depth grows away from the camera, ours is negative there.
    float3 pixelMotion = float3(motion.xy * frame.size, -motion.z);
    RTXDI_GIReservoir found = RTXDI_LoadGIReservoir(layout, pixel, FOUND_RESERVOIRS);
    return RTXDI_GITemporalResampling(
        pixel, surface, pixelMotion, KEPT_RESERVOIRS, found, random, runtime, layout, settings);
}

[shader("compute")]
[numthreads(RTXDI_BOILING_FILTER_GROUP_SIZE, RTXDI_BOILING_FILTER_GROUP_SIZE, 1)]
void main(uint2 pixel : SV_DispatchThreadID, uint2 pixelInGroup : SV_GroupThreadID)
{
    // The filter compares all threads of a group, so those beyond the picture take part too.
    bool isInPicture = all(pixel < frame.size);
    RTXDI_GIReservoir reservoir = RTXDI_EmptyGIReservoir();
    if (isInPicture)
        reservoir = resample(pixel);
    RTXDI_GIBoilingFilter(pixelInGroup, BOILING_FILTER_STRENGTH, reservoir);
    if (isInPicture)
        RTXDI_StoreGIReservoir(reservoir, reservoirLayout(), pixel, FOUND_RESERVOIRS);
}
