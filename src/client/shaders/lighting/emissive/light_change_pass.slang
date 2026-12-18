// Finds out where the light of emissive blocks has changed since last frame, for light_confidence_pass.slang. One
// pixel of every square had kept what lit it. Lighting the same place with the same pick again shows whether its
// emitter has gone, moved, dimmed or got hidden. An emitter that is new shows in what this frame has picked. After
// the temporal gradients of NVIDIA's RTXDI, "Computing Denoiser Confidence Inputs using RTXDI".
import common.color;
import common.frame;
import common.gbuffer_surface;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_grid;
import lighting.emissive.light_sample;

[[vk::binding(5, 1)]] Texture2D<float4> diffuseImage;
[[vk::binding(6, 1)]] Texture2D<uint4> lightSamples;
[[vk::binding(7, 1)]] Texture2D<uint4> prevLightSamples;
// How much light has come or gone, and how much there is or was: whichever is more.
[[vk::binding(8, 1)]] [[vk::image_format("rg16f")]] RWTexture2D<float2> lightChangeOutput;
[[vk::binding(9, 1)]] StructuredBuffer<PackedReservoir> prevReservoirs;
// Binding 10 has this frame's.

// Finds the pixel of a square that was the one to keep its pick last frame, and where it was then. Its neighbours
// then were other pixels' places, so at most a few of a square are, and mostly one.
bool findKept(uint2 square, out uint2 pixel, out uint2 prevPixel)
{
    pixel = 0;
    prevPixel = 0;
    for (uint i = 0; i < SAMPLE_SPACING * SAMPLE_SPACING; i++)
    {
        pixel = square * SAMPLE_SPACING + uint2(i % SAMPLE_SPACING, i / SAMPLE_SPACING);
        if (any(pixel >= frame.size))
            continue;

        float2 prevUv = pixelUv(pixel) + motionVectorImage[pixel].xy;
        if (any(prevUv < 0) || any(prevUv >= 1))
            continue;

        prevPixel = min(uint2(prevUv * frame.size), frame.size - 1);
        if (all(prevPixel == sampledPixel(prevPixel / SAMPLE_SPACING, frame.frameIndex - 1)))
            return true;
    }
    return false;
}

// How much less or more light the kept pick of last frame gives now, with the sign of the change. 0 without any.
float changeOfKept(uint2 square)
{
    uint2 pixel, prevPixel;
    if (!frame.has(Feature::ReservoirHistory) || !findKept(square, pixel, prevPixel))
        return 0;

    LightSample kept = LightSample.unpack(prevLightSamples[prevPixel / SAMPLE_SPACING]);
    if (kept.weight <= 0 || !isLit(albedoImage[pixel].a))
        return 0;

    // The reservoirs know what was there. Something else may have moved in front of it.
    VisibleSurface surface = loadVisibleSurface(pixel);
    Reservoir before = Reservoir.unpack(prevReservoirs[prevPixel.x + prevPixel.y * frame.size.x]);
    if (surface.isHand || !surface.isLike(before.normal, before.viewZ, surface.viewZ + motionVectorImage[pixel].z))
        return 0;

    Emitter emitter;
    if (!emitterOf(kept.key, emitter))
        return -kept.light;

    float3 point = emitter.samplePoint(kept.point);
    RayQuery<RAY_FLAG_NONE> query;
    float3 tint = emitterTint(query, surface.rayOrigin(point - surface.position), kept.key, emitter, point);
    return arrivingLight(emitter, surface.position, point, tint, kept.weight) - kept.light;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 square : SV_DispatchThreadID)
{
    if (any(square * SAMPLE_SPACING >= frame.size))
        return;

    // All that the denoiser gets here. A change only matters by its share of that.
    uint2 middle = min(square * SAMPLE_SPACING + SAMPLE_SPACING / 2, frame.size - 1);
    float present = luminance(diffuseImage[middle].rgb);

    float change = changeOfKept(square);
    // What it had picked hasn't been there last frame, so none of the kept ones could tell.
    LightSample picked = LightSample.unpack(lightSamples[square]);
    float appeared = picked.weight > 0 && isNewEmitter(picked.key) ? picked.light : 0;
    lightChangeOutput[square] = float2(abs(change) + appeared, present + max(-change, 0));
}
