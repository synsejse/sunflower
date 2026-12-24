// Lets each surface choose between the path that this frame has found for it and the one that it had kept from the
// frames before, by NVIDIA's ReSTIR PT, see restir_pt_paths.hlsli.
import common.frame;
import common.noise;
import geometry.ray_traversal;
import lighting.indirect.light_path;
import lighting.indirect.restir_pt_bridge;
import lighting.reservoir_history;

[[vk::binding(0, 1)]] Texture2D<float4> motionVectorImage;
[[vk::binding(1, 1)]] Texture2D<uint4> surfacePointImage;
[[vk::binding(2, 1)]] Texture2D<uint4> prevSurfacePointImage;
// Last frame's, see lightConfidence.
[[vk::binding(3, 1)]] Texture2D<float> prevLightConfidence;

#define class struct
#include <Rtxdi/PT/ReSTIRPTParameters.h>
[[vk::binding(4, 1)]] RWStructuredBuffer<RTXDI_PackedPTReservoir> reservoirs;
#include "lighting/rtxdi_reservoirs.slang"

RAB_Surface RAB_GetGBufferSurface(int2 pixel, bool previousFrame)
{
    if (!previousFrame)
        return RAB_Surface::of(surfacePointImage[pixel], false);
    if (!frame.has(Kept::PtReservoirs) || any(pixel < 0) || any(pixel >= int2(frame.size)))
        return RAB_EmptySurface();
    return RAB_Surface::of(prevSurfacePointImage[pixel], true);
}

// What last frame has kept lies where the camera was then.
struct MovedReservoirs
{
    __subscript(uint index) -> RTXDI_PackedPTReservoir
    {
        get
        {
            RTXDI_PackedPTReservoir reservoir = reservoirs[index];
            if (index >= reservoirLayout().reservoirArrayPitch * KEPT_RESERVOIRS)
                reservoir.Data0.xyz = asuint(asfloat(reservoir.Data0.xyz) - frame.cameraDelta);
            return reservoir;
        }
        set
        {
            reservoirs[index] = newValue;
        }
    }
};
static MovedReservoirs movedReservoirs;

#define RTXDI_PT_RESERVOIR_BUFFER movedReservoirs
#define RTXDI_ENABLE_BOILING_FILTER
#define RTXDI_BOILING_FILTER_GROUP_SIZE 8
#include "lighting/indirect/restir_pt_paths.hlsli"
#include <Rtxdi/PT/BoilingFilter.hlsli>
#define const
#include <Rtxdi/PT/TemporalResampling.hlsli>
#undef const

static const float DEPTH_THRESHOLD = 0.1;
static const float NORMAL_THRESHOLD = 0.6;
// Frames that a sample may live on for.
static const float MAX_AGE = 30;
// How little brighter than its surroundings a sample may be before it is dropped, up to 1.
static const float BOILING_FILTER_STRENGTH = 0.2;

RTXDI_PTReservoir resample(uint2 pixel)
{
    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_PT_TEMPORAL_RESAMPLING_RANDOM_SEED);
    float4 motion = motionVectorImage[pixel];
    float confidence = lightConfidence(prevLightConfidence, pixelAt(pixelUv(pixel) + motion.xy));

    RTXDI_PTTemporalResamplingParameters settings = (RTXDI_PTTemporalResamplingParameters)0;
    settings.depthThreshold = DEPTH_THRESHOLD;
    settings.normalThreshold = NORMAL_THRESHOLD;
    settings.maxHistoryLength = uint(round(MAX_HISTORY * confidence));
    settings.enableAgeBasedRejection = 1;
    // Different for each pixel, so that samples of the same frame don't all go at once.
    settings.maxReservoirAge = uint(MAX_AGE * (0.5 + 0.5 * RTXDI_GetNextRandom(random)));
    settings.enableFallbackSampling = 1;
    // Swaps pixels with their neighbours, off in the library. It keeps them from having the same sample as last frame.
    settings.enablePermutationSampling = 1;
    settings.uniformRandomNumber = RTXDI_JenkinsHash(frame.frameIndex);

    RTXDI_PTTemporalResamplingRuntimeParameters runtime = RTXDI_EmptyPTTemporalResamplingRuntimeParameters();
    runtime.pixelPosition = pixel;
    runtime.reservoirPosition = pixel;
    // Its depth grows away from the camera, ours is negative there.
    runtime.motionVector = float3(motion.xy * frame.size, -motion.z);
    runtime.cameraPos = frame.eye;
    runtime.prevCameraPos = frame.prevEye - frame.cameraDelta;
    // RTXDI adds how far this is from the one before, for engines whose positions are relative to the camera then.
    runtime.prevPrevCameraPos = runtime.prevCameraPos;

    RTXDI_RuntimeParameters frameParameters = (RTXDI_RuntimeParameters)0;
    frameParameters.frameIndex = frame.frameIndex;
    bool pickedPrevious = false;
    RAB_PathTracerUserData user = (RAB_PathTracerUserData)0;
    return RTXDI_PTTemporalResampling(settings, runtime, shiftSettings(), reconnectionSettings(), frameParameters,
        reservoirLayout(), random, reservoirArrays(), pickedPrevious, user);
}

[shader("compute")]
[numthreads(RTXDI_BOILING_FILTER_GROUP_SIZE, RTXDI_BOILING_FILTER_GROUP_SIZE, 1)]
void main(uint2 pixel : SV_DispatchThreadID, uint2 pixelInGroup : SV_GroupThreadID)
{
    // The filter compares all threads of a group, so those beyond the picture take part too.
    bool isInPicture = all(pixel < frame.size);
    RTXDI_PTReservoir reservoir = RTXDI_EmptyPTReservoir();
    if (isInPicture)
        reservoir = resample(pixel);
    if (hasBoilingFilter())
        RTXDI_PTBoilingFilter(pixelInGroup, BOILING_FILTER_STRENGTH, reservoir);
    if (isInPicture)
        RTXDI_StorePTReservoir(reservoir, reservoirLayout(), pixel, FOUND_RESERVOIRS);
}
