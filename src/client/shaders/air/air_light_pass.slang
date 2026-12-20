// Finds the light in the air: for each cell of air_grid.slang, how much of the sun or the moon reaches it and how much
// glow there is from emissive blocks. Each frame adds a random point of the cell to the average of the last ones, taken
// from where that part of the world was in the grid.
import air.air_grid;
import common.color;
import common.frame;
import common.math;
import common.noise;
import common.noise_texture;
import geometry.ray_traversal;
import geometry.terrain;
import lighting.emissive.light_grid;
import sky.atmosphere;
import translucency.water_glass;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
// See air_visibility_pass.slang.
[[vk::binding(1, 1)]] Texture2D<float> reachImage;
[[vk::binding(2, 1)]] Sampler3D<float4> prevSunlight;
[[vk::binding(3, 1)]] Sampler3D<float4> prevGlow;
// The share of the light that arrives, colored behind glass and water, and how many frames both averages are made of.
[[vk::binding(4, 1)]] [[vk::image_format("rgba16f")]] RWTexture3D<float4> sunlightOutput;
// Light per block of air, to the fourth power of how bright it looks, and 1, or 0 in empty cells.
[[vk::binding(5, 1)]] [[vk::image_format("rgba16f")]] RWTexture3D<float4> glowOutput;

static const uint RANDOM_STREAM = 3;
// At 60 Hz these are close to the old 16 and 32 frame averages. Cap the work of forgetting at high rates.
static const float SUN_SECONDS = 0.25;
static const float GLOW_SECONDS = 0.5;
static const float MIN_SUN_FRAMES = 4;
static const float MAX_SUN_FRAMES = 16;
static const float FAST_SHARE = 0.5;
// For cells that have just come into view.
static const uint REVEALED_SAMPLES = 4;
// Keeps points off the surface that ends their column.
static const float SURFACE_GAP = 0.05;

// What daylight is worth in shafts through glass and water, per unit of their color.
static const float TINT_GAIN = 4;

static const float GLOW_RANGE = 128;
// How many emitters compete for the shadow ray of a point.
static const uint GLOW_CANDIDATES = 8;
static const uint GLOW_POINTS = 3;
// The light that floods Complementary Shaders' grid spreads to the six neighbours of a block and loses a little each
// time. In open air that ends up as exp(-GLOW_DECAY * r) * GLOW_SPREAD / r.
static const float GLOW_DECAY = 0.648;
static const float GLOW_SPREAD = 0.396;
// Where nothing of it is left to see.
static const float GLOW_RADIUS = 16;
// Less than this is too little of a sample to go by.
static const float MIN_FILLED = 0.1;
// Too little to be worth a shadow ray.
static const float MIN_GLOW = 1e-6;
// The fraction of the golden ratio, whose multiples stay apart from each other.
static const float GOLDEN = 0.61803399;

// Beams that the waves above bundle, in the color that water gives to light.
float3 waterTint(float3 position, float3 waterColor)
{
    float2 coordinate = position.xz + frame.cameraWorldPosition.xz;
    float2 wind = float2(frame.driftSeconds * 0.01, 0);
    float waves = sampleNoise(coordinate * 0.012 - wind).g + sampleNoise(coordinate * 0.05 + wind).g;
    float sharpness = max(2.5 - 0.025 * length(position.xz), 0.8333) * 1.3;
    waves = pow(waves * 0.5, sharpness) * sharpness * 1.3;
    return normalize(waterColor * (2 - waterColor) + 1e-4) * float3(0.24, 0.22, 0.26) * waves
        * (1 + frame.sunVisibility - frame.rainFactor);
}

// Stops at what is opaque and remembers the nearest glass or water.
struct ShaftFilter : IHitFilter
{
    SceneHit translucent = SceneHit.none();

    [mutating]
    bool stopsAt(SceneHit hit)
    {
        if (hit.hasFlag(FLAG_WATER_MASK))
            return false;
        if (!hit.isTranslucent())
            return hit.isSolid();

        float alpha = sampleSurface(hit, hit.surface(frame.lightDirection), 0).a;
        if (alpha >= TRANSLUCENT_ALPHA && hit.distance < translucent.distance)
            translucent = hit;
        return false;
    }
};

// Light of the sun, the moon or the End at a place, 1 where nothing is in its way. Glass and water tint it, whose
// colors count less by `tintShare`.
float3 sunlightAt(inout RayQuery<RAY_FLAG_NONE> query, float3 position, float3 tintShare)
{
    RayDesc ray = { position, 0, frame.lightDirection, MAX_DISTANCE };
    ShaftFilter filter = {};
    SceneHit blocker = traverse(query, ray,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES,
        MASK_OPAQUE | MASK_TRANSLUCENT | MASK_SHADOW_ONLY, filter);
    if (blocker.exists())
        return 0;

    SceneHit translucent = filter.translucent;
    if (!translucent.exists())
        return 1;

    Surface surface = translucent.surface(frame.lightDirection);
    float3 tint = isWater(surface.translucentBlock)
        ? waterTint(surface.position, surface.tint.rgb)
        : normalize(sampleSurface(translucent, surface, 0).rgb + 1e-4) * 0.5;
    return pow2(tint * TINT_GAIN) * tintShare;
}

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

// Light of an emitter in the air along a segment on average, unless something shades it, and a point of the segment
// that is more likely the more of the light is there.
float3 emitterGlow(Emitter emitter, Segment segment, float noise, inout Random random, out float3 point)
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
    return emitter.haze() * (GLOW_SPREAD * stride * sum / (segment.end - segment.start));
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
    float weightSum = 0;
    for (uint i = 0; i < GLOW_CANDIDATES; i++)
    {
        uint key;
        float probability;
        float3 point;
        Emitter emitter = cell.draw((i + noise.x) / GLOW_CANDIDATES, random, key, probability);
        float3 glow = emitterGlow(emitter, segment, frac(noise.y + i * GOLDEN), random, point)
            / (probability * GLOW_CANDIDATES);
        float weight = luminance(glow);
        glowSum += glow;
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
    return glowSum * lightGridCoverage(middle);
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
    if (any(uv < 0) || any(uv > 1) || distance > GRID_RANGE)
        return {};

    float3 place = gridUv(uv, sliceAt(distance));
    float4 sunlight = prevSunlight.SampleLevel(place, 0);
    // Sunlight and the history length need the coverage at the center, even when only the glow is filtered.
    float filled = prevGlow.SampleLevel(place, 0).a;
    if (filled < MIN_FILLED)
        return {};

    float3 glow = 0;
    if (hasGlow)
    {
        float4 filtered = filteredGlow(place);
        if (filtered.a < MIN_FILLED)
            return {};
        glow = filledShare(filtered.rgb, filtered.a);
    }
    return { filledShare(sunlight.rgb, filled), glow, sunlight.a / filled };
}

// The camera ray through a random place of a cell's column. `noise` from 0 to 1.
Segment segmentIn(uint3 cell, float2 noise)
{
    float2 uv = min(columnUv(cell.xy + noise), 1);
    Segment segment = { rayThrough(uv), sliceStart(cell.z), sliceStart(cell.z + 1) };

    // Where a surface ends the column, only the light before it is ever seen.
    float viewZ = viewZImage[min(uint2(uv * frame.size), frame.size - 1)];
    float surfaceDistance = rayDistance(segment.direction, viewZ);
    if (surfaceDistance > segment.start && surfaceDistance < segment.end)
        segment.end = max(surfaceDistance - SURFACE_GAP, segment.start + 1e-3);
    return segment;
}

// Whether any pixel shows air of a cell, or of one next to it that it is blended with.
bool isSeen(uint3 cell)
{
    return sliceStart(max(cell.z, 1) - 1) <= reachImage[cell.xy];
}

// Compare each sample with its own reprojected history. This keeps a stationary edge from looking like a
// change of light. Negative history lengths mark lanes that cannot vote, including partial workgroups.
groupshared float3 changes[8][8];

float2 fastShare(uint2 lane)
{
    float2 sum = 0;
    float2 squares = 0;
    float count = 0;
    for (int y = -1; y <= 1; y++)
        for (int x = -1; x <= 1; x++)
        {
            int2 at = int2(lane) + int2(x, y);
            if (any(at < 0) || any(at >= 8))
                continue;
            float3 neighbor = changes[at.y][at.x];
            if (neighbor.z < 0)
                continue;
            sum += neighbor.xy;
            squares += neighbor.xy * neighbor.xy;
            count++;
        }

    if (count < 4)
        return 0;

    // Require agreement beyond three standard errors. Never spread a neighbor's light into this cell.
    float2 mean = sum / count;
    float2 error = sqrt(max(squares / count - mean * mean, 0) / (count - 1));
    float2 threshold = 3 * error + float2(0.35, 0.5);
    float2 local = changes[lane.y][lane.x].xy;
    return select((abs(mean) > threshold) & (local * mean > 0), FAST_SHARE, 0);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint3 cell : SV_DispatchThreadID, uint3 groupThread : SV_GroupThreadID)
{
    bool valid = all(cell.xy < gridColumns());
    bool seen = valid && isSeen(cell);
    AirLight history = {};
    float3 sunlight = 0;
    float3 glow = 0;
    if (seen)
    {
        bool hasSunlight = frame.has(Feature::VolumetricLight) && frame.dimension != Dimension::Nether;
        bool hasGlow = frame.has(Feature::ColoredLightFog)
            && sliceStart(cell.z) < min(GLOW_RANGE, frame.renderDistanceBlocks);
        float3 tintShare = frame.dimension == Dimension::Overworld && frame.sunVisibility >= 0.5
            ? 1 / sqrt(shaftColor())
            : 1;

        float3 middle = frame.eye
            + rayThrough(min(columnUv(cell.xy + 0.5), 1)) * 0.5 * (sliceStart(cell.z) + sliceStart(cell.z + 1));
        Random random = Random(cell.xy + cell.z * uint2(977, 1571), frame.frameIndex, RANDOM_STREAM);
        history = loadHistory(middle, hasGlow);
        uint samples = history.frames < 1 ? REVEALED_SAMPLES : 1;
        float2 noise = spatiotemporalNoise(cell.xy + cell.z * uint2(19, 47), frame.frameIndex);
        RayQuery<RAY_FLAG_NONE> query;
        for (uint i = 0; i < samples; i++)
        {
            Segment segment = segmentIn(cell, float2(noise.y, random.next()));
            float along = frac(noise.x + float(i) / samples);
            if (hasSunlight)
                sunlight += sunlightAt(query, segment.at(along), tintShare) / samples;
            if (hasGlow)
                glow += glowAlong(query, segment, random.next2(), random) / samples;
        }
    }

    // Sun visibility is near [0,1]. Lamp power varies by orders of magnitude, so compare relative changes.
    float sunDelta = luminance(sunlight - history.sunlight);
    float glowDelta = luminance(glow - history.glow) / max(luminance(history.glow), MIN_GLOW);
    changes[groupThread.y][groupThread.x] = float3(sunDelta, glowDelta, history.frames - 1);
    GroupMemoryBarrierWithGroupSync();
    if (!valid)
        return;
    if (!seen)
    {
        sunlightOutput[cell] = 0;
        glowOutput[cell] = 0;
        return;
    }

    float sunFrames = clamp(frame.smoothedFps * SUN_SECONDS, MIN_SUN_FRAMES, MAX_SUN_FRAMES);
    float glowFrames = clamp(frame.smoothedFps * GLOW_SECONDS, 2 * MIN_SUN_FRAMES, 2 * MAX_SUN_FRAMES);
    float frames = min(history.frames + 1, glowFrames);
    float2 share = 1 / float2(min(frames, sunFrames), frames);
    if (history.frames >= 2)
        share = max(share, fastShare(groupThread.xy));
    sunlightOutput[cell] = roundToHalf(float4(lerp(history.sunlight, sunlight, share.x), frames));
    glowOutput[cell] = roundToHalf(float4(lerp(history.glow, glow, share.y), 1));
}
