// Lets each surface choose between its own emitter and those of a few neighbours, and lights it with the result.
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import lighting.direct_light;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_grid;
import lighting.emissive.light_sample;

[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> emissiveDiffuseOutput;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> emissiveSpecularOutput;
// What lit one pixel of every square, for light_change_pass.slang.
[[vk::binding(7, 1)]] [[vk::image_format("rgba32ui")]] RWTexture2D<uint4> lightSampleOutput;
// Binding 8 has last frame's.
[[vk::binding(9, 1)]] StructuredBuffer<PackedReservoir> reservoirs;

static const uint RANDOM_STREAM = 1;
static const uint NEIGHBORS = 4;
static const float RADIUS_PIXELS = 24;
static const float GOLDEN_ANGLE = 2.39996323;
// How far a neighbour may be off this surface's plane, relative to its distance from the camera.
static const float MAX_PLANE_DISTANCE = 0.02;
// What neighbours count for once a pixel has gathered enough by itself. They see other lights than this one along the
// edges of shadows, which would dim these, and make pixels too alike for the denoiser.
static const float MIN_NEIGHBOR_SHARE = 0.1;
static const float FULL_CONFIDENCE = 21;

struct Candidate
{
    VisibleSurface surface;
    Reservoir reservoir;
};

Reservoir loadReservoir(uint2 pixel)
{
    return Reservoir.unpack(reservoirs[pixel.x + pixel.y * frame.size.x]);
}

void shade(uint2 pixel, out float4 diffuse, out float4 specular, out LightSample picked)
{
    diffuse = 0;
    specular = 0;
    picked = LightSample.none();
    if (!isLit(albedoImage[pixel].a))
        return;

    Candidate candidates[NEIGHBORS + 1];
    candidates[0] = { loadVisibleSurface(pixel), loadReservoir(pixel) };
    VisibleSurface surface = candidates[0].surface;
    uint count = 1;

    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float neighborShare = lerp(1, MIN_NEIGHBOR_SHARE, saturate(candidates[0].reservoir.confidence / FULL_CONFIDENCE));
    float turn = random.next() * TWO_PI;
    for (uint i = 0; i < NEIGHBORS; i++)
    {
        float angle = turn + i * GOLDEN_ANGLE;
        float distance = RADIUS_PIXELS * sqrt((i + random.next()) / NEIGHBORS);
        int2 position = int2(pixel) + int2(round(float2(cos(angle), sin(angle)) * distance));
        if (any(position < 0) || any(position >= int2(frame.size)) || all(position == int2(pixel)))
            continue;

        // Neighbours in full shadow have nothing to offer. Counting them would darken the edge of the shadow.
        Reservoir reservoir = loadReservoir(position);
        if (reservoir.weight <= 0 || dot(reservoir.normal, surface.normal) < 0.9)
            continue;

        VisibleSurface neighbor = loadVisibleSurface(position);
        float planeDistance = abs(dot(neighbor.position - surface.position, surface.geometricNormal));
        if (planeDistance > MAX_PLANE_DISTANCE * abs(surface.viewZ))
            continue;

        reservoir.confidence *= neighborShare;
        candidates[count++] = { neighbor, reservoir };
    }

    // Each emitter counts by how likely its pixel was to find it, compared to all pixels here: the balance heuristic.
    // That way no light gets lost or counts twice, however different the surfaces are.
    Selection selection = Selection();
    for (uint i = 0; i < count; i++)
    {
        Reservoir reservoir = candidates[i].reservoir;
        Emitter emitter;
        if (reservoir.weight <= 0 || !emitterOf(reservoir.key, emitter))
            continue;

        float3 point = emitter.samplePoint(reservoir.point);
        float own = 0;
        float all = 0;
        float value = 0;
        for (uint j = 0; j < count; j++)
        {
            float there = importance(candidates[j].surface, emitter, point);
            if (j == 0)
                value = there;
            there *= candidates[j].reservoir.confidence;
            all += there;
            if (j == i)
                own = there;
        }
        if (own > 0)
            selection.add(random, reservoir.key, reservoir.point, value, own / all * value * reservoir.weight);
    }

    float weight = selection.weight();
    Emitter emitter;
    if (weight <= 0 || !emitterOf(selection.key, emitter))
        return;

    float3 point = emitter.samplePoint(selection.point);
    float3 origin = surface.rayOrigin(point - surface.position);
    RayQuery<RAY_FLAG_NONE> query;
    float3 tint = emitterTint(query, origin, selection.key, emitter, point, surface.isHand);
    weight *= lightGridCoverage(surface.position);
    // Not of the hands, which are elsewhere in the world each frame. A hidden emitter counts: it may come out.
    if (!surface.isHand)
    {
        float arriving = arrivingLight(emitter, surface.position, point, tint, weight);
        picked = { selection.key, selection.point, weight, arriving };
    }
    if (all(tint <= 0))
        return;

    DirectLight light = directLight(surface, emitter, point);
    float distance = length(point - surface.position);
    diffuse = float4(light.diffuse * tint * weight, distance);
    specular = float4(light.specular * tint * weight, distance);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    float4 diffuse, specular;
    LightSample picked;
    shade(pixel, diffuse, specular, picked);
    emissiveDiffuseOutput[pixel] = diffuse;
    emissiveSpecularOutput[pixel] = specular;

    uint2 square = pixel / SAMPLE_SPACING;
    if (all(pixel == sampledPixel(square, frame.frameIndex)))
        lightSampleOutput[square] = picked.pack();
}
