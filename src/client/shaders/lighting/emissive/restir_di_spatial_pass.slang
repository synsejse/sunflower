// Lets each surface choose between its own emitter and those of a few neighbours, and lights it with the result.
import common.color;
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
// For gi_diffuse_pass.slang, see relief_light.slang. Only valid with Feature.SmoothRelief.
[[vk::binding(8, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> directionOutput;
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

Reservoir loadReservoir(uint2 pixel)
{
    return Reservoir.unpack(reservoirs[pixel.x + pixel.y * frame.size.x]);
}

void shade(uint2 pixel, out float4 diffuse, out float4 specular, out float3 direction, out LightSample picked)
{
    diffuse = 0;
    specular = 0;
    direction = 0;
    picked = LightSample.none();
    if (!isLit(albedoImage[pixel].a))
        return;

    VisibleSurface surface = loadVisibleSurface(pixel);
    float highlightShare = directSpecularShare(surface.roughness);
    Reservoir own = loadReservoir(pixel);
    Emitter ownEmitter = {};
    float3 ownPoint = 0;
    float ownValue = 0;
    if (own.weight > 0 && emitterOf(own.key, ownEmitter))
    {
        ownPoint = ownEmitter.samplePoint(own.point);
        ownValue = importance(surface, highlightShare, ownEmitter, ownPoint);
    }

    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float neighborShare = lerp(1, MIN_NEIGHBOR_SHARE, saturate(own.confidence / FULL_CONFIDENCE));
    float turn = random.next() * TWO_PI;

    // Each neighbour is weighed against the pixel itself alone, by how likely either was to find an emitter, as if all
    // neighbours were like it. The pairs count equally, and the pixel keeps the share of those that have no neighbour.
    // That way no light gets lost or counts twice, however different the surfaces are, and only one neighbour has to be
    // remembered at a time: "pairwise MIS" in the paper of Lin et al.
    Selection selection = Selection();
    float ownShare = 1;
    for (uint i = 0; i < NEIGHBORS; i++)
    {
        float angle = turn + i * GOLDEN_ANGLE;
        float distance = RADIUS_PIXELS * sqrt((i + random.next()) / NEIGHBORS);
        int2 position = int2(pixel) + int2(round(float2(cos(angle), sin(angle)) * distance));
        if (any(position < 0) || any(position >= int2(frame.size)) || all(position == int2(pixel)))
            continue;

        // Neighbours in full shadow have nothing to offer. Counting them would darken the edge of the shadow.
        Reservoir reservoir = loadReservoir(position);
        Emitter emitter;
        if (reservoir.weight <= 0 || dot(reservoir.normal, surface.normal) < 0.9
            || !emitterOf(reservoir.key, emitter))
            continue;

        VisibleSurface neighbor = loadVisibleSurface(position);
        float planeDistance = abs(dot(neighbor.position - surface.position, surface.geometricNormal));
        if (planeDistance > MAX_PLANE_DISTANCE * abs(surface.viewZ))
            continue;

        float neighborHighlightShare = directSpecularShare(neighbor.roughness);
        float confidence = reservoir.confidence * neighborShare * NEIGHBORS;
        if (ownValue > 0)
        {
            float there = importance(neighbor, neighborHighlightShare, ownEmitter, ownPoint) * confidence;
            ownShare -= there / (ownValue * own.confidence + there) / NEIGHBORS;
        }

        float3 point = emitter.samplePoint(reservoir.point);
        float value = importance(surface, highlightShare, emitter, point);
        float there = importance(neighbor, neighborHighlightShare, emitter, point) * confidence;
        if (value > 0 && there > 0)
        {
            float share = there / (value * own.confidence + there) / NEIGHBORS;
            selection.add(random, reservoir.key, reservoir.point, value, value * reservoir.weight * share);
        }
    }
    if (ownValue > 0)
        selection.add(random, own.key, own.point, ownValue, ownValue * own.weight * ownShare);

    float weight = selection.weight();
    Emitter emitter;
    if (weight <= 0 || !emitterOf(selection.key, emitter))
        return;

    float3 point = emitter.samplePoint(selection.point);
    float3 origin = surface.rayOrigin(point - surface.position);
    RayQuery<RAY_FLAG_NONE> query;
    float3 tint = emitterTint(query, origin, selection.key, emitter, point);
    weight *= lightGridCoverage(surface.position);
    // A hidden emitter counts: it may come out.
    picked = { selection.key, selection.point, weight, arrivingLight(emitter, surface.position, point, tint, weight) };
    if (all(tint <= 0))
        return;

    DirectLight light = directLight(surface, highlightShare, emitter, point);
    float distance = length(point - surface.position);
    direction = (point - surface.position) / max(distance, 1e-3);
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
    float3 direction;
    LightSample picked;
    shade(pixel, diffuse, specular, direction, picked);
    emissiveDiffuseOutput[pixel] = diffuse;
    emissiveSpecularOutput[pixel] = specular;
    if (frame.has(Feature::SmoothRelief))
        directionOutput[pixel] = float4(direction * luminance(denoisableLight(diffuse.rgb)), 0);

    uint2 square = pixel / SAMPLE_SPACING;
    if (all(pixel == sampledPixel(square, frame.frameIndex)))
        lightSampleOutput[square] = picked.pack();
}
