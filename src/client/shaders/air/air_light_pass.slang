// Finds the light in the air: for each cell of air_grid.slang, how much of the sun or the moon reaches it and how much
// glow there is from emissive blocks. Each frame adds a random point of the cell to the average of the last ones, taken
// from where that part of the world was in the grid.
import air.air_grid;
import common.color;
import common.frame;
import common.math;
import common.noise;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.emissive.light_grid;
import sky.atmosphere;
import translucency.translucent_rays;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
// See air_reach_pass.slang.
[[vk::binding(1, 1)]] Texture2D<float> reachImage;
[[vk::binding(2, 1)]] Sampler3D<float4> prevSunlight;
[[vk::binding(3, 1)]] Sampler3D<float4> prevGlow;
// Sunlight times the number of frames in its average, and that number. Unseen cells hold 0 of both, so the frame count
// also weighs what a filtered sample takes from each cell.
[[vk::binding(4, 1)]] [[vk::image_format("rgba16f")]] RWTexture3D<float4> sunlightOutput;
// Light per block of air, to the fourth power of how bright it looks, and 1, or 0 in empty cells.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture3D<float4> glowOutput;

static const uint RANDOM_STREAM = 3;
// Keep the averaging time steady as the frame rate varies, within the limits of the half-float histories.
static const float SUN_SECONDS = 0.25;
static const float GLOW_SECONDS = 0.5;
static const float MIN_SUN_FRAMES = 4;
static const float MAX_SUN_FRAMES = 16;
// For cells that have just come into view.
static const uint REVEALED_SAMPLES = 4;
// Keeps points off the surface that ends their column.
static const float SURFACE_GAP = 0.05;
// In blocks.
static const float MIN_SEGMENT = 1e-3;

// How many emitters compete for the shadow ray of a point.
static const uint GLOW_CANDIDATES = 8;
static const uint GLOW_POINTS = 3;
// The light that floods Complementary Shaders' grid spreads to the six neighbours of a block and loses a little each
// time. In open air that ends up as exp(-GLOW_DECAY * r) * GLOW_SPREAD / r.
static const float GLOW_DECAY = 0.648;
static const float GLOW_SPREAD = 0.396;
// How far from an emitter it fades to nothing.
static const float GLOW_RADIUS = 16;
// Less than this is too little of a sample to go by.
static const float MIN_FILLED = 0.1;
// Too little to be worth a shadow ray.
static const float MIN_GLOW = 1e-6;
// The fraction of the golden ratio, whose multiples stay apart from each other.
static const float GOLDEN = 0.61803399;

// The part of a camera ray that lies in a cell.
struct Segment
{
    float3 direction;
    float start;
    float end;

    float3 at(float share)
    {
        return frame.eye + direction * lerp(start, end, share);
    }
};

// The share of an emitter's haze that is in the air along a segment on average, unless something shades it, and a point
// of the segment that is more likely the more of it is there.
float glowShare(Emitter emitter, Segment segment, float noise, inout Random random, out float3 point)
{
    float3 toEmitter = emitter.position - frame.eye;
    float closest = dot(toEmitter, segment.direction);
    float offsetSquared = max(dot(toEmitter, toEmitter) - closest * closest, 0);
    point = segment.at(noise);
    if (offsetSquared >= GLOW_RADIUS * GLOW_RADIUS)
        return 0;

    // Evenly spaced points in terms of asinh(x / width) take the 1 / r out of the integral, so that few of them do.
    float width = sqrt(offsetSquared + GLOW_SPREAD * GLOW_SPREAD);
    float first = asinh((segment.start - closest) / width);
    float stride = (asinh((segment.end - closest) / width) - first) / GLOW_POINTS;
    float sum = 0;
    for (uint i = 0; i < GLOW_POINTS; i++)
    {
        float position = first + (i + noise) * stride;
        float value = exp(-GLOW_DECAY * width * cosh(position));
        sum += value;
        if (random.next() * sum < value)
            point = frame.eye + segment.direction * (closest + width * sinh(position));
    }
    // Even the last of the glow is visible, so that it would end at an edge.
    float fade = pow2(1 - pow2(offsetSquared / (GLOW_RADIUS * GLOW_RADIUS)));
    return GLOW_SPREAD * fade * stride * sum / (segment.end - segment.start);
}

// The glow of all emitters along a segment, of which one that is drawn decides about their shadows.
float3 glowAlong(inout RayQuery<RAY_FLAG_NONE> query, Segment segment, float2 noise, inout Random random)
{
    float3 middle = segment.at(0.5);
    LightCell cell = LightCell(middle);
    if (cell.isEmpty())
        return 0;

    Emitter chosen = {};
    uint chosenKey = 0;
    float3 chosenPoint = 0;
    float3 glowSum = 0;
    float shareSum = 0;
    float weightSum = 0;
    for (uint i = 0; i < GLOW_CANDIDATES; i++)
    {
        uint key;
        float probability;
        float3 point;
        Emitter emitter = cell.draw((i + noise.x) / GLOW_CANDIDATES, random, key, probability);
        float share = glowShare(emitter, segment, frac(noise.y + i * GOLDEN), random, point)
            / (probability * GLOW_CANDIDATES);
        float3 glow = emitter.haze() * share;
        float weight = luminance(glow);
        glowSum += glow;
        shareSum += share;
        weightSum += weight;
        if (random.next() * weightSum >= weight)
            continue;

        chosen = emitter;
        chosenKey = key;
        chosenPoint = point;
    }
    // The ray speaks for all candidates, whose colors would be noisier if only one of them was left.
    if (weightSum < MIN_GLOW || isShaded(query, chosenPoint, chosenKey, chosen, chosen.samplePoint(random.next2())))
        return 0;
    // Light that floods a grid never gets brighter than at its lamps. The blocks of a lava ocean would add up to
    // several times that, and only the glow would be left of the land around it.
    float limited = 1 / sqrt(sqrt(1 + pow4(shareSum)));
    return glowSum * (limited * lightGridCoverage(middle));
}

struct AirLight
{
    float3 sunlight;
    float3 glow;
    // 0 if nothing has been found.
    float frames;
};

// Keep the filter centered on the reprojected point. A random offset carries a lamp's glow to a different side
// each frame. The four corners of a tetrahedron give each axis equal weight, a quarter cell to either side.
float4 filteredGlow(float3 place)
{
    float3 offset = 0.25 / float3(gridColumns(), SLICES);
    return 0.25 * (prevGlow.SampleLevel(place + offset, 0)
        + prevGlow.SampleLevel(place + offset * float3(1, -1, -1), 0)
        + prevGlow.SampleLevel(place + offset * float3(-1, 1, -1), 0)
        + prevGlow.SampleLevel(place + offset * float3(-1, -1, 1), 0));
}

AirLight loadHistory(float3 position, bool hasGlow)
{
    if (!frame.has(Kept::Volumetrics))
        return {};

    float3 prevPosition = position + frame.cameraDelta;
    float2 uv = clipUv(mul(frame.prevWorldToClip, float4(prevPosition, 1)));
    float distance = length(prevPosition - frame.prevEye);
    if (!isOnScreen(uv) || distance > GRID_RANGE)
        return {};

    float3 place = gridUv(uv, sliceAt(distance));
    float4 sunlight = prevSunlight.SampleLevel(place, 0);
    if (sunlight.a < MIN_FILLED)
        return {};

    float3 glow = 0;
    if (hasGlow)
    {
        float4 filtered = filteredGlow(place);
        if (filtered.a < MIN_FILLED)
            return {};
        glow = filledShare(filtered.rgb, filtered.a);
    }
    return { filledShare(sunlight.rgb, sunlight.a), glow, sunlight.a };
}

// Whoever sees as far as this is shown some of the cell, as it is blended with the one before it.
float blendedStart(uint3 cell)
{
    return sliceStart(max(cell.z, 1) - 1);
}

// The camera ray through a random place of a cell's column, as far as it is in the cell. `noise` from 0 to 1. False if
// something hides the cell there.
//
// No point may lie behind a surface, or the light inside of a house would shine on its roof.
bool segmentIn(uint3 cell, float2 noise, out Segment segment)
{
    float2 uv = min(columnUv(cell.xy + noise), 1);
    segment = { rayThrough(uv), sliceStart(cell.z), sliceStart(cell.z + 1) };
    float surfaceDistance = rayDistance(segment.direction, viewZImage[pixelAt(uv)]);
    if (surfaceDistance < blendedStart(cell))
        return false;

    segment.end = min(segment.end, max(surfaceDistance - SURFACE_GAP, 2 * MIN_SEGMENT));
    segment.start = min(segment.start, segment.end - MIN_SEGMENT);
    return true;
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint3 cell : SV_DispatchThreadID)
{
    if (any(cell.xy >= gridColumns()))
        return;
    if (reachImage[cell.xy] < blendedStart(cell))
    {
        sunlightOutput[cell] = 0;
        if (frame.has(Feature::ColoredLightFog))
            glowOutput[cell] = 0;
        return;
    }

    bool hasSunlight = frame.has(Feature::VolumetricLight) && frame.dimension != Dimension::Nether;
    bool hasGlow = frame.has(Feature::ColoredLightFog)
        && sliceStart(cell.z) < min(GLOW_RANGE, frame.renderDistanceBlocks);
    float3 middle = frame.eye
        + rayThrough(min(columnUv(cell.xy + 0.5), 1)) * 0.5 * (sliceStart(cell.z) + sliceStart(cell.z + 1));
    float beamWidth = COLUMN_PIXELS * frame.pixelSpread * length(middle - frame.eye);
    Random random = Random(cell.xy + cell.z * uint2(977, 1571), frame.frameIndex, RANDOM_STREAM);
    AirLight history = loadHistory(middle, hasGlow);
    // Lightning takes the place of the light that shadows go by, but shafts stay those of the sun or the moon.
    float3 shaftDirection = frame.lightningLight > 0
        ? (frame.sunVisibility >= 0.5 ? frame.sunDirection : -frame.sunDirection)
        : frame.lightDirection;
    float3 sunlight = 0;
    float3 glow = 0;
    uint samples = history.frames < 1 ? REVEALED_SAMPLES : 1;
    float2 noise = spatiotemporalNoise(cell.xy + cell.z * uint2(19, 47), frame.frameIndex);
    RayQuery<RAY_FLAG_NONE> query;
    uint found = 0;
    for (uint i = 0; i < samples; i++)
    {
        Segment segment;
        if (!segmentIn(cell, float2(noise.y, random.next()), segment))
            continue;

        found++;
        float along = frac(noise.x + float(i) / samples);
        if (hasSunlight)
            sunlight += sunShare(query, segment.at(along), shaftDirection, frame.cameraMedium, SUN_MASK, beamWidth);
        if (hasGlow)
            glow += glowAlong(query, segment, random.next2(), random);
    }
    if (found == 0)
    {
        sunlightOutput[cell] = float4(history.sunlight * history.frames, history.frames);
        if (frame.has(Feature::ColoredLightFog))
            glowOutput[cell] = history.frames > 0 ? float4(history.glow, 1) : 0;
        return;
    }
    sunlight /= found;
    glow /= found;

    float sunFrames = clamp(frame.smoothedFps * SUN_SECONDS, MIN_SUN_FRAMES, MAX_SUN_FRAMES);
    float glowFrames = clamp(frame.smoothedFps * GLOW_SECONDS, 2 * MIN_SUN_FRAMES, 2 * MAX_SUN_FRAMES);
    float frames = min(history.frames + 1, glowFrames);
    float2 share = 1 / float2(min(frames, sunFrames), frames);
    sunlightOutput[cell] = roundToHalf(float4(lerp(history.sunlight, sunlight, share.x) * frames, frames));
    if (frame.has(Feature::ColoredLightFog))
        glowOutput[cell] = roundToHalf(float4(lerp(history.glow, glow, share.y), 1));
}
