// Marches through the air in front of each surface, at half resolution, and adds up the light that it scatters towards
// the camera or gives off: rays of sun and moon, the Nether's storm, the End's beams, and the glow around emissive
// blocks. volumetric_history_pass.slang averages the result over time.
//
// The shapes and colors are those of Complementary Shaders, but rays find what is in the light where that looks into a
// shadow map or a grid of flooded light.
import air.air_layer;
import air.dimension_volumes;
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
[[vk::binding(1, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(2, 1)]] Texture2D<float4> translucentMulImage;
[[vk::binding(3, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> volumetricsOutput;
[[vk::binding(4, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> lightFogOutput;

static const uint RANDOM_STREAM = 3;

// How far Complementary Shaders' shadow map reaches. Beyond it, samples are few and go without a ray here too.
static const float SHADOWED_RANGE = 188;
static const float WATER_RANGE = 128;
static const float END_RANGE = 1536;
static const uint OVERWORLD_STEPS = 10;
static const uint END_STEPS = 45;
static const uint END_FAR_STEPS = 15;
static const float FAR_EXPONENT = 2.5;
// What daylight is worth in shafts through glass and water, per unit of their color.
static const float TINT_GAIN = 4;

static const float GLOW_RANGE = 128;
static const uint GLOW_MAX_CELLS = 32;
// Shadow rays in each cell, and how many emitters compete for each of them.
static const uint GLOW_RAYS = 2;
static const uint GLOW_CANDIDATES = 2;
static const uint GLOW_POINTS = 4;
// The light that floods Complementary Shaders' grid spreads to the six neighbours of a block and loses a little each
// time. In open air that ends up as exp(-GLOW_DECAY * r) * GLOW_SPREAD / r.
static const float GLOW_DECAY = 0.648;
static const float GLOW_SPREAD = 0.396;
// Where nothing of it is left to see.
static const float GLOW_RADIUS = 16;
// The fraction of the golden ratio, whose multiples stay apart from each other.
static const float GOLDEN = 0.61803399;
// Too little to be worth a shadow ray.
static const float MIN_GLOW = 1e-5;

// A pixel's camera ray and what it meets.
struct View
{
    float3 direction;
    // MAX_DISTANCE in the sky.
    float distance;
    // `distance` without a translucent surface.
    float translucentDistance;
    float3 transmission;

    bool isTinted()
    {
        return translucentDistance < distance;
    }
};

// Spreads the samples of a ray: where each one lies, and which share of all the air's light it stands for.
struct March
{
    // The distance that weights are relative to.
    float range;
    float nearRange;
    float exponent;
    float curve;
    uint nearSteps;
    uint farSteps;

    float distanceOf(uint index, float jitter)
    {
        if (index <= nearSteps)
            return pow((index + jitter) / nearSteps, exponent) * nearRange;
        return lerp(nearRange, range, pow((index - nearSteps + jitter) / farSteps, FAR_EXPONENT));
    }

    // Of all the air up to a distance. The differences between samples don't depend on how they are spread.
    float weightUpTo(float distance)
    {
        return smoothstep(0, 1, pow(distance / range, curve));
    }
};

float smoke(float3 position)
{
    float3 coordinate = position * 0.0015;
    float3 wind = frame.seconds * float3(0, 0.001, -0.002);
    float smoke = 0.65 * noise3D(coordinate + wind) + 0.25 * noise3D((coordinate - wind) * 3)
        + 0.10 * noise3D((coordinate + wind) * 9);
    return smoothstep(0, 1, smoothstep(0, 1, smoothstep(0, 1, smoke)));
}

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

// Light of the sun, the moon or the End at a point of a camera ray, 1 where nothing is in its way. Glass and water tint
// it, whose colors count less by `tintShare`.
float3 sunlightAt(inout RayQuery<RAY_FLAG_NONE> query, View view, float distance, float3 tintShare)
{
    float3 origin = frame.eye + view.direction * distance;
    RayDesc ray = { origin, 0, frame.lightDirection, MAX_DISTANCE };
    ShaftFilter filter = {};
    SceneHit blocker = traverse(query, ray,
        RAY_FLAG_ACCEPT_FIRST_HIT_AND_END_SEARCH | RAY_FLAG_CULL_BACK_FACING_TRIANGLES,
        MASK_OPAQUE | MASK_TRANSLUCENT | MASK_SHADOW_ONLY, filter);
    if (blocker.exists())
        return 0;

    SceneHit translucent = filter.translucent;
    if (translucent.exists())
    {
        Surface surface = translucent.surface(frame.lightDirection);
        float3 tint = isWater(surface.translucentBlock)
            ? waterTint(surface.position, surface.tint.rgb)
            : normalize(sampleSurface(translucent, surface, 0).rgb + 1e-4) * 0.5;
        return pow2(tint * TINT_GAIN) * tintShare;
    }

    // All light under water has come through its surface, so this is where the map ends.
    bool underwater = frame.cameraMedium == Medium::Water;
    if (underwater && !view.isTinted())
        return 0;
    if (frame.dimension != Dimension::Overworld || !view.isTinted() || distance <= view.translucentDistance)
        return 1;

    // Shafts behind a water surface take on more of its color.
    float3 tint = underwater
        ? pow(view.transmission * 2.8, frame.sunVisibility * 3 * saturate(origin.y * 0.03))
        : 0.1 + 0.9 * pow4(view.transmission * 1.7);
    return lerp(1, tint, saturate(61.9 - frame.cameraWorldPosition.y));
}

// Adds up the light along a camera ray. `tintShare` as in sunlightAt.
float3 marchLight(inout RayQuery<RAY_FLAG_NONE> query, March march, View view, float end, float3 tintShare,
                  float jitter)
{
    bool isEnd = frame.dimension == Dimension::End;
    float smokePower = frame.has(Feature::LightshaftSmoke) ? pow2(1 - end / march.range) : 0;
    uint lastStep = march.nearSteps + (end > march.nearRange ? march.farSteps : 0);
    float3 light = 0;
    float lastWeight = 0;
    for (uint i = 0; i <= lastStep; i++)
    {
        bool isNear = i <= march.nearSteps;
        float distance = march.distanceOf(i, jitter);
        if (distance >= end)
        {
            if (isNear || isEnd)
                break;
            distance = end;
        }

        float3 density = isNear ? sunlightAt(query, view, distance, tintShare) : isEnd ? 1 : frame.cameraSkyLight;
        float weight = march.weightUpTo(distance);
        density *= weight - lastWeight;
        lastWeight = weight;
        if (all(density <= 0))
            continue;

        if (smokePower > 0)
            density *= pow(smoke(worldPosition(view.direction, distance)), smokePower);
        if (distance > view.translucentDistance)
            density *= view.transmission;
        if (isEnd)
            density *= endBeams(view.direction, distance);
        light += density;
    }
    return light;
}

// Light of the sun or the moon that the Overworld's air scatters on its way past the camera.
float3 lightshafts(inout RayQuery<RAY_FLAG_NONE> query, View view, float jitter)
{
    bool underwater = frame.cameraMedium == Medium::Water;
    bool isDay = frame.sunVisibility >= 0.5;
    float rain = pow2(frame.rainFactor);
    float lowSun = pow2(1 - frame.noonFactor);
    float far = frame.renderDistanceBlocks;
    float3 color = skyPalette.lightshaft;
    float3 tintShare = 1;
    float strength = 1 - blindnessOrDarkness();

    // How strongly the surroundings ask for shafts. They always do under water and in sandstorms.
    float sense = underwater ? 1 : lerp(frame.lightshaftSense, 1, frame.inDry * frame.rainFactor);
    color *= 1 + 0.6 * frame.inDry * frame.rainFactor;
    if (isDay)
    {
        tintShare = 1 / sqrt(color);
    }
    else
    {
        sense = 0;
        float night = 0.3 + 0.4 * rain + 0.5 * max(far - view.distance, 0) / far;
        strength *= lerp(night, 1, frame.inPaleGarden);
        color = normalize(pow(color, 1 - max(1 - 1.5 * frame.nightFactor, 0) + frame.rainFactor));
        color *= 0.0766 + 0.0766 * frame.screenBrightness;
    }
    sense = lerp(sense, 1, frame.inPaleGarden);
    strength *= 1 + 3 * frame.inPaleGarden * (1 - frame.sunVisibility);

    // Looking along the rays shows them best, and the sky overhead hardly at all.
    float rainyNight = (1 - frame.sunVisibility) * frame.rainFactor;
    float towardsLight = 0.5 + 0.5 * dot(view.direction, frame.lightDirection);
    float lowness = lerp(pow2(1 - max(view.direction.y, 0)), 1, 0.5 * sense);
    lowness = pow(smoothstep(0, 1, lowness), min(view.distance / far, 1) * (3 - 2 * sense));
    strength *= lerp(lowness * towardsLight, 1, 0.4 * rainyNight);
    strength *= min(abs(frame.sunDirection.y) - 0.05, 0.15) / 0.15;
    strength *= lerp(lowSun * 0.875 + 0.125, 1, max(sense, rain)) * (1.4 - 0.4 * frame.rainFactor);
    if (strength < 1e-4)
        return 0;

    March march;
    march.range = underwater ? WATER_RANGE : max(far * 0.98, WATER_RANGE);
    march.nearRange = min(lerp(min(far * 0.98, SHADOWED_RANGE), 100, sense), march.range);
    march.exponent = lerp(2, 1.5, sense);
    march.curve = lerp(0.9, 0.5, max(sense, frame.rainFactor));
    march.nearSteps = uint(OVERWORLD_STEPS * (1 + 0.5 * sense));
    march.farSteps = 1;
    float3 light = marchLight(query, march, view, min(view.distance, march.range), tintShare, jitter);

    color = pow(color, 0.5 + (0.5 + 0.25 * frame.sunVisibility) * (1 - frame.noonFactor) * (1 - frame.rainFactor)
        + 0.3 * frame.rainFactor);
    color *= 1 - (0.3 + 0.3 * frame.noonFactor) * frame.rainFactor - 0.5 * rainyNight
        + frame.sunVisibility * lowSun * (1 - frame.rainFactor);
    light *= color;
    float3 sulfurous = luma(light) * float3(1, 1, 1 - 0.5 * frame.inSulfurCaves);
    return lerp(light, sulfurous, frame.inSulfurCaves) * strength;
}

// The End's beams stand all the way to the horizon, so whatever is about to vanish there lets them through.
float3 beamsOfTheEnd(inout RayQuery<RAY_FLAG_NONE> query, View view, float jitter)
{
    float border = 1 - exp(-3 * pow(min(view.translucentDistance, END_RANGE) / frame.renderDistanceBlocks, 4));
    float end = lerp(min(view.distance, END_RANGE), END_RANGE, border);
    view.translucentDistance = lerp(min(view.translucentDistance, END_RANGE), END_RANGE, border);

    March march;
    march.range = END_RANGE;
    march.nearRange = min(frame.renderDistanceBlocks * 0.98, SHADOWED_RANGE);
    march.exponent = 1.3;
    march.curve = 0.55;
    march.nearSteps = END_STEPS;
    march.farSteps = END_FAR_STEPS;
    return marchLight(query, march, view, end, 1, jitter) * (1 - blindnessOrDarkness());
}

// Light of an emitter in the air between `start` and `end` of a camera ray unless something shades it, and a point
// `along` the ray that is more likely the more of the light is there.
float3 emitterGlow(Emitter emitter, float3 direction, float start, float end, float noise, inout Random random,
                   out float along)
{
    float3 toEmitter = emitter.position - frame.eye;
    float closest = dot(toEmitter, direction);
    float offsetSquared = max(dot(toEmitter, toEmitter) - closest * closest, 0);
    along = clamp(closest, start, end);
    if (offsetSquared >= GLOW_RADIUS * GLOW_RADIUS)
        return 0;

    float reach = sqrt(GLOW_RADIUS * GLOW_RADIUS - offsetSquared);
    start = max(start, closest - reach);
    end = min(end, closest + reach);
    if (start >= end)
        return 0;

    // Evenly spaced points in terms of asinh(x / width) take the 1 / r out of the integral, so that few of them do.
    float width = sqrt(offsetSquared + GLOW_SPREAD * GLOW_SPREAD);
    float first = asinh((start - closest) / width);
    float stride = (asinh((end - closest) / width) - first) / GLOW_POINTS;
    float sum = 0;
    for (uint i = 0; i < GLOW_POINTS; i++)
    {
        float position = first + (i + noise) * stride;
        float distance = closest + width * sinh(position);
        float3 offset = direction * distance;
        float nearness = max(1 - length(offset * float3(1, 2, 1)) / min(GLOW_RANGE, frame.renderDistanceBlocks), 0);
        float value = exp(-GLOW_DECAY * width * cosh(position)) * nearness * pow2(min(distance / 32, 1));
        sum += value;
        if (random.next() * sum < value)
            along = distance;
    }
    return emitter.haze() * (GLOW_SPREAD * stride * sum);
}

// The glow of all emitters along the part of a camera ray that lies in one cell of the light grid. `noise` should be
// spread evenly over neighbouring pixels.
//
// `distanceSum` grows by the distance of what glows times its brightness.
float3 cellGlow(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, float start, float end, float2 noise,
                inout Random random, inout float distanceSum)
{
    float3 middle = frame.eye + direction * 0.5 * (start + end);
    LightCell cell = LightCell(middle);
    if (cell.isEmpty())
        return 0;

    float3 cellSum = 0;
    for (uint ray = 0; ray < GLOW_RAYS; ray++)
    {
        Emitter chosen = {};
        uint chosenKey = 0;
        float chosenAlong = 0;
        float3 glowSum = 0;
        float weightSum = 0;
        for (uint i = 0; i < GLOW_CANDIDATES; i++)
        {
            uint key;
            float probability, along;
            uint index = ray + i * GLOW_RAYS;
            float entryNoise = (index + noise.x) / (GLOW_RAYS * GLOW_CANDIDATES);
            Emitter emitter = cell.draw(entryNoise, random, key, probability);
            float3 glow = emitterGlow(emitter, direction, start, end, frac(noise.y + index * GOLDEN), random, along)
                / (probability * GLOW_RAYS * GLOW_CANDIDATES);
            float weight = luminance(glow);
            glowSum += glow;
            weightSum += weight;
            if (random.next() * weightSum >= weight)
                continue;

            chosen = emitter;
            chosenKey = key;
            chosenAlong = along;
        }
        if (weightSum < MIN_GLOW)
            continue;

        // The ray speaks for all candidates, whose colors would be noisier if only one of them was left.
        float3 origin = frame.eye + direction * chosenAlong;
        if (isShaded(query, origin, chosenKey, chosen, chosen.samplePoint(random.next2())))
            continue;

        cellSum += glowSum;
        distanceSum += weightSum * chosenAlong;
    }
    return cellSum * lightGridCoverage(middle);
}

// The colored glow of the air around emissive blocks, on average along GLOW_RANGE. Goes from cell to cell of the light
// grid, so that each light is only looked for where it reaches. The last component is how far away it is, or 0.
float4 coloredLightFog(inout RayQuery<RAY_FLAG_NONE> query, View view, float2 noise, inout Random random)
{
    float range = min(view.distance, min(GLOW_RANGE, frame.renderDistanceBlocks));
    // Never parallel to the sides of a cell.
    float3 slope = select(abs(view.direction) < 1e-4, 1e-4, view.direction);
    float3 fromCorner = frame.eye - frame.lightGridOrigin;

    float3 glow = 0;
    float weightSum = 0;
    float distanceSum = 0;
    float start = 0;
    for (uint i = 0; i < GLOW_MAX_CELLS && start < range; i++)
    {
        float3 cell = floor((fromCorner + slope * (start + 1e-2)) / CELL_BLOCKS);
        float3 exits = ((cell + step(0, slope)) * CELL_BLOCKS - fromCorner) / slope;
        float end = min(max(min3(exits.x, exits.y, exits.z), start + 1e-2), range);
        float3 part = cellGlow(query, view.direction, start, end, frac(noise + i * GOLDEN), random,
            distanceSum);
        weightSum += luminance(part);
        glow += part * (0.5 * (start + end) > view.translucentDistance ? view.transmission : 1);
        start = end;
    }
    if (frame.dimension == Dimension::Nether)
        glow *= frame.netherColor * 5;
    glow *= (1 - blindnessOrDarkness()) / min(GLOW_RANGE, frame.renderDistanceBlocks);
    return float4(glow, weightSum > 0 ? min(distanceSum / weightSum, range) : 0);
}

// Lightshafts or beams, linear, or the storm.
AirLayer volumetrics(inout RayQuery<RAY_FLAG_NONE> query, View view, float jitter)
{
    if (!frame.has(Feature::VolumetricLight) || frame.cameraMedium == Medium::Lava)
        return AirLayer();

    switch (frame.dimension)
    {
    case Dimension::Nether:
        return netherStorm(view.direction, view.distance, view.translucentDistance, view.transmission, jitter);
    case Dimension::End:
        return AirLayer(beamsOfTheEnd(query, view, jitter) * frame.volumetricIntensity, 1);
    default:
        return AirLayer(lightshafts(query, view, jitter) * frame.volumetricIntensity, 1);
    }
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    uint2 pixel = texel * VOLUMETRIC_DIVISOR;
    if (any(pixel >= frame.size))
        return;

    View view;
    view.direction = cameraRay(pixel);
    float viewZ = viewZImage[pixel];
    view.distance = viewZ == SKY_VIEW_Z ? MAX_DISTANCE : rayDistance(view.direction, viewZ);
    float translucentDistance = translucentAddImage[pixel].a;
    view.translucentDistance = translucentDistance > 0 ? translucentDistance : view.distance;
    view.transmission = translucentMulImage[pixel].rgb;

    float2 noise = spatiotemporalNoise(texel, frame.frameIndex);
    Random random = Random(texel, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;
    AirLayer air = volumetrics(query, view, noise.x);
    volumetricsOutput[texel] = max(float4(air.light, air.transmittance.x), 0);

    bool hasLightFog = frame.has(Feature::ColoredLightFog) && frame.cameraMedium != Medium::Lava;
    lightFogOutput[texel] = hasLightFog ? max(coloredLightFog(query, view, noise, random), 0) : 0;
}
