// Traces one ray for the light that a surface reflects, as gi_diffuse_pass.slang does, and keeps what it finds
// as a sample for ReSTIR GI: Ouyang et al., "ReSTIR GI: Path Resampling for Real-Time Path Tracing", by NVIDIA's RTXDI.
// Runs once for each of frame.indirectRays.
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.surface_point;
import lighting.direct_light;
import lighting.indirect.indirect_ray;
import lighting.indirect.light_path;
import lighting.rtxdi_bridge;
#include <Rtxdi/GI/ReSTIRGIParameters.h>

[[vk::binding(5, 1)]] [[vk::image_format("rgba32ui")]] RWTexture2D<uint4> surfacePointOutput;
[[vk::binding(6, 1)]] RWStructuredBuffer<RTXDI_PackedGIReservoir> reservoirs;

#define RTXDI_GI_RESERVOIR_BUFFER reservoirs
#include "lighting/rtxdi_reservoirs.slang"
#include <Rtxdi/GI/Reservoir.hlsli>

struct RayIndex
{
    // The first one starts the reservoir, all others compete with what it holds.
    uint value;
};
[[vk::push_constant]] ConstantBuffer<RayIndex> rayIndex;

RTXDI_GIReservoir sampleOf(IndirectRay ray, VisibleSurface surface)
{
    return RTXDI_MakeGIReservoir(surface.position + ray.direction * ray.bounce.distance, ray.bounce.normal,
        ray.bounce.radiance, ray.pdf);
}

// One of two samples, more likely the one that brings more light.
RTXDI_GIReservoir pick(uint2 pixel, RAB_Surface surface, RTXDI_GIReservoir before, RTXDI_GIReservoir after)
{
    RTXDI_RandomSamplerState random =
        RTXDI_InitRandomSampler(pixel, frame.frameIndex, RTXDI_GI_GENERATE_INITIAL_SAMPLES_RANDOM_SEED);
    float beforePdf = RAB_GetGISampleTargetPdfForSurface(before.position, before.radiance, surface);
    float afterPdf = RAB_GetGISampleTargetPdfForSurface(after.position, after.radiance, surface);

    before.M = rayIndex.value;
    RTXDI_GIReservoir picked = RTXDI_EmptyGIReservoir();
    RTXDI_CombineGIReservoirs(picked, before, 0.5, beforePdf);
    bool isAfter = RTXDI_CombineGIReservoirs(picked, after, RTXDI_GetNextRandom(random), afterPdf);
    RTXDI_FinalizeGIResampling(picked, 1, picked.M * (isAfter ? afterPdf : beforePdf));
    // All rays of a frame together count as one sample, so that the past fades at the same pace.
    picked.M = 1;
    return picked;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    RTXDI_ReservoirBufferParameters layout = reservoirLayout();
    // restir_di_temporal_pass.slang has done it otherwise.
    bool keepsSurface = rayIndex.value == 0 && !frame.has(Feature::EmissiveLights);
    if (!isLit(albedoImage[pixel].a))
    {
        if (keepsSurface)
            surfacePointOutput[pixel] = NO_SURFACE_POINT;
        RTXDI_StoreGIReservoir(RTXDI_EmptyGIReservoir(), layout, pixel, FOUND_RESERVOIRS);
        return;
    }

    VisibleSurface surface = loadVisibleSurface(pixel);
    if (keepsSurface)
        surfacePointOutput[pixel] = packSurfacePoint(surface);
    IndirectRay ray = IndirectRay(pixel, surface, rayIndex.value, sharedSpecularShare(surface.roughness));
    RTXDI_GIReservoir found = sampleOf(ray, surface);
    if (rayIndex.value > 0)
        found = pick(pixel, RAB_Surface(surface), RTXDI_LoadGIReservoir(layout, pixel, FOUND_RESERVOIRS), found);
    RTXDI_StoreGIReservoir(found, layout, pixel, FOUND_RESERVOIRS);
}
