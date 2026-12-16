// Lets each surface choose between what its own rays have found and what those of a few neighbours have, checks that
// nothing is in front of what comes from a neighbour, and adds the light of emissive blocks from the ReSTIR DI passes.
import common.color;
import common.frame;
import common.gbuffer_surface;
import common.math;
import common.noise;
import foliage.foliage;
import geometry.anisotropic;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.indirect.gi_bounce;
import lighting.indirect.gi_reservoir;
import translucency.translucent_rays;

// Empty without Feature.EmissiveLights.
[[vk::binding(5, 1)]] Texture2D<float4> emissiveDiffuseImage;
[[vk::binding(6, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> diffuseOutput;
// Binding 7 has last frame's.
[[vk::binding(8, 1)]] RWStructuredBuffer<PackedGiReservoir> reservoirs;

static const uint RANDOM_STREAM = 7;
static const uint NEIGHBORS = 3;
static const float RADIUS_PIXELS = 20;
static const float GOLDEN_ANGLE = 2.39996323;
// How far a neighbour may be off this surface's plane, relative to its distance from the camera.
static const float MAX_PLANE_DISTANCE = 0.02;
// What neighbours count for once a pixel has gathered enough by itself. They mostly help those that have just come into
// view. Next to a block they see past it, and at a share of 0.25 a pixel there would be up to 16 % too bright.
static const float MIN_NEIGHBOR_SHARE = 0.05;
static const float FULL_CONFIDENCE = 21;
// How far in front of a point its ray ends, as the wind may have moved the leaf that it was on.
static const float POINT_MARGIN = 0.05;
// Own samples are checked again once in this many frames, by whole groups of threads so that the others are done early.
static const uint CHECK_INTERVAL = 4;
static const uint GROUP_SIZE = 8;

uint indexOf(uint2 pixel)
{
    return pixel.x + pixel.y * frame.size.x;
}

GiReservoir loadReservoir(uint2 pixel)
{
    return GiReservoir.unpack(reservoirs[indexOf(pixel)]);
}

// Whether it is this pixel's turn to check its own sample.
bool isChecked(uint2 pixel)
{
    uint2 group = pixel / GROUP_SIZE;
    return (group.x + 2 * group.y + frame.frameIndex) % CHECK_INTERVAL == 0;
}

// How much a surface may learn from what has been found at another pixel: the confidence there, or 0.
float neighborConfidence(int2 position, uint2 pixel, VisibleSurface surface)
{
    if (any(position < 0) || any(position >= int2(frame.size)) || all(position == int2(pixel)))
        return 0;

    VisibleSurface neighbor = loadVisibleSurface(position);
    float planeDistance = abs(dot(neighbor.position - surface.position, surface.geometricNormal));
    if (isPlant(neighbor.foliage) || dot(neighbor.normal, surface.normal) < 0.9
        || planeDistance > MAX_PLANE_DISTANCE * abs(surface.viewZ))
        return 0;

    // Those that have found no light count as well, or the others would count for too much.
    return loadReservoir(position).confidence;
}

// What is left of the light from a sample on its way to a surface, besides ownTint for `isOwn`. The surface's own rays have met nothing in between, at
// most some frames ago, so only solid blocks count for `isOwn`: grass that the wind has moved into the way since would
// sprinkle meadows with black dots.
float3 visibleShare(GiSample sample, VisibleSurface surface, bool isOwn)
{
    float3 direction = sample.directionFrom(surface.position);
    float3 origin = surface.rayOrigin(direction);
    float distance = sample.isSky ? MAX_DISTANCE : length(sample.point - origin) - POINT_MARGIN;
    uint flags = isOwn ? RAY_FLAG_CULL_NON_OPAQUE : 0;
    uint mask = sample.isSky && !isOwn ? MASK_OPAQUE | MASK_TRANSLUCENT : MASK_OPAQUE;

    // As wide as those of gi_diffuse_pass.slang, or neighbours would see through leaves in other places.
    RayQuery<RAY_FLAG_NONE> query;
    return wideShare(query, origin, direction, distance, flags, mask, RayFootprint.cone(DIFFUSE_SPREAD));
}

// Light over pi, and the distance that it came from.
float4 gather(uint2 pixel)
{
    VisibleSurface surface = loadVisibleSurface(pixel);
    GiReservoir own = loadReservoir(pixel);
    float ownDensity = own.weight > 0 ? own.sample.densityOn(surface) : 0;
    float ownLight = luminance(own.sample.radiance) * ownDensity * own.weight;

    Random random = Random(pixel, frame.frameIndex, RANDOM_STREAM);
    float turn = random.next() * TWO_PI;
    int2 neighbors[NEIGHBORS];
    float confidences[NEIGHBORS];
    float confidenceSum = 0;
    [ForceUnroll]
    for (uint i = 0; i < NEIGHBORS; i++)
    {
        float angle = turn + i * GOLDEN_ANGLE;
        float distance = RADIUS_PIXELS * sqrt((i + random.next()) / NEIGHBORS);
        neighbors[i] = int2(pixel) + int2(round(float2(cos(angle), sin(angle)) * distance));
        // Those on plants are rarely on the same blade, and see quite different things.
        confidences[i] = isPlant(surface.foliage) ? 0 : neighborConfidence(neighbors[i], pixel, surface);
        confidenceSum += confidences[i];
    }
    float neighborShare = lerp(1, MIN_NEIGHBOR_SHARE, saturate(own.confidence / FULL_CONFIDENCE));
    confidenceSum *= neighborShare;

    // Each neighbour is weighed against the pixel itself alone, by how likely either was to find a sample, as if it had
    // the confidence of all neighbours. The results count by its share of that. That way no light gets lost or counts
    // twice, however different the surfaces are, and only one neighbour has to be remembered at a time: "pairwise MIS"
    // in the paper of Lin et al. All of that is by area around the sample, so there is no Jacobian to multiply with.
    uint2 selected = pixel;
    float total = 0;
    float ownShare = confidenceSum > 0 ? 0 : 1;
    [ForceUnroll]
    for (uint i = 0; i < NEIGHBORS; i++)
    {
        if (confidences[i] <= 0)
            continue;

        VisibleSurface neighbor = loadVisibleSurface(neighbors[i]);
        GiReservoir reservoir = loadReservoir(neighbors[i]);
        GiSample sample = reservoir.sample;
        float part = confidences[i] * neighborShare / confidenceSum;

        if (ownLight > 0)
        {
            float here = ownDensity * own.confidence;
            float there = own.sample.isShiftable(neighbor.position, surface.position)
                ? own.sample.densityOn(neighbor) * confidenceSum : 0;
            ownShare += part * here / (here + there);
        }
        if (reservoir.weight <= 0 || !sample.isShiftable(neighbor.position, surface.position))
            continue;

        float density = sample.densityOn(surface);
        float here = density * own.confidence;
        float there = sample.densityOn(neighbor) * confidenceSum;
        if (there <= 0)
            continue;

        float light = luminance(sample.radiance) * density * reservoir.weight * part * there / (here + there);
        total += light;
        if (random.next() * total < light)
            selected = neighbors[i];
    }
    total += ownLight * ownShare;
    if (random.next() * total < ownLight * ownShare)
        selected = pixel;
    if (total <= 0)
        return float4(0, 0, 0, MAX_DISTANCE);

    // Loaded again, as keeping it would take more registers all the while.
    bool isOwn = all(selected == pixel);
    GiSample sample = loadReservoir(selected).sample;
    float3 share = isOwn ? sample.ownTint : 1;
    if (!isOwn || isChecked(pixel))
        share *= visibleShare(sample, surface, isOwn);

    if (all(share <= 0))
    {
        if (isOwn)
        {
            // Something has moved into the way since, so the next frame must not pick this up again.
            reservoirs[indexOf(pixel)].weight = 0;
        }
        else if (ownLight > 0)
        {
            // What a neighbour has found is hidden from here. A black dot would stand out, so the pixel's own has to do.
            sample = loadReservoir(pixel).sample;
            total = ownLight;
            share = sample.ownTint;
        }
    }

    // What it was picked for and how much light it has cancel out, which leaves its color and the brightness of all.
    float3 light = clampRadiance(sample.radiance / luminance(sample.radiance) * total);
    return float4(light * share, sample.isSky ? MAX_DISTANCE : length(sample.point - surface.position));
}

[shader("compute")]
[numthreads(GROUP_SIZE, GROUP_SIZE, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    if (!isLit(albedoImage[pixel].a))
    {
        diffuseOutput[pixel] = 0;
        return;
    }

    float4 emissive = frame.has(Feature::EmissiveLights) ? emissiveDiffuseImage[pixel] : 0;
    diffuseOutput[pixel] = withEmissiveLight(gather(pixel), emissive);
}
