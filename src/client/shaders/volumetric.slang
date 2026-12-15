// Marches through the air in front of each surface, at half resolution, and adds up the light that it scatters towards
// the camera or gives off: rays of sun and moon, the glow around emissive blocks, the Nether's storm and the End's
// beams. composite.slang lays the result over the picture.
import atmosphere;
import color;
import dimension_volumes;
import frame;
import lights;
import lighting;
import noise;
import terrain;
import tracing;

[[vk::binding(0, 1)]] Texture2D<float> viewZImage;
[[vk::binding(1, 1)]] Texture2D<float4> translucentAddImage;
[[vk::binding(2, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> volumetricsOutput;

static const uint RANDOM_STREAM = 3;

static const uint SHAFT_STEPS = 16;
static const float SHAFT_RANGE = 192;
static const float UNDERWATER_RANGE = 56;
// The share of light that the air scatters per block, over 4, as the phase function is 1 on average.
static const float NOON_SCATTERING = 0.00040;
static const float LOW_SUN_SCATTERING = 0.0013;
static const float NIGHT_SCATTERING = 0.00055;
static const float WATER_SCATTERING = 0.0045;
// Dust makes the rays of a low sun more golden than the light that reaches the ground.
static const float3 LOW_SUN_TINT = float3(1.25, 0.78, 0.48);
// Rain leaves little direct light, so it has to scatter much more of it.
static const float RAIN_GAIN = 2.5;
static const float3 SMOKE_WIND = float3(0.55, 0.10, 0.35);

static const float GLOW_RANGE = 96;
static const uint GLOW_MAX_CELLS = 24;
// Shadow rays in each cell, and how many emitters compete for each of them.
static const uint GLOW_RAYS = 2;
static const uint GLOW_CANDIDATES = 2;
static const float GLOW_SCATTERING = 0.0075;
// The Nether has light everywhere, so that less of it is enough.
static const float NETHER_GLOW = 0.2;
// Glows approach this brightness, so that a lake of lava doesn't hide everything behind its own.
static const float GLOW_LIMIT = 0.30;
// The fraction of the golden ratio, whose multiples stay apart from each other.
static const float GOLDEN = 0.61803399;
// Keeps the middle of a glow from outshining the lamp.
static const float GLOW_MIN_RADIUS = 0.45;
// A light in the hand lights the air all around the camera.
static const float HELD_GLOW = 0.35;
// Too little to be worth a shadow ray.
static const float MIN_GLOW = 1e-4;

// Smoke that curls through the light, 1 on average.
float smoke(float3 position, float distance)
{
    float3 drifting = position - SMOKE_WIND * frame.seconds;
    float3 bent = drifting * 0.065 + 0.8 * valueNoise(drifting * 0.031 + float3(0, frame.seconds * 0.03, 0));
    float wisps = valueNoise(bent) * 0.5 + valueNoise(bent * 2.6 + 7.7) * 0.32
        + valueNoise(bent * 6.1 - float3(0, frame.seconds * 0.12, 0)) * 0.18;
    float density = 0.12 + 2.1 * smoothstep(0.32, 0.70, wisps);
    // Steps far away are too long to show any of it.
    return lerp(1, density, exp(-distance / 110));
}

// Beams that the waves above bundle, the same all the way down along the light.
float underwaterBeams(float3 position)
{
    float2 surface = position.xz - frame.lightDirection.xz * (position.y / max(frame.lightDirection.y, 0.2));
    float waves = valueNoise(float3(surface * 0.42, frame.seconds * 0.55)) * 0.6
        + valueNoise(float3(surface * 1.05 + 9.1, frame.seconds * 0.8)) * 0.4;
    return 0.15 + 2.6 * smoothstep(0.46, 0.78, waves);
}

// Light of the sun or the moon that the air scatters on its way past the camera.
float3 lightshafts(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, float distance, float jitter)
{
    bool underwater = frame.cameraMedium == MEDIUM_WATER;
    float range = min(distance, underwater ? UNDERWATER_RANGE : min(frame.renderDistanceBlocks, SHAFT_RANGE));

    bool isSun = dot(frame.lightDirection, frame.sunDirection) > 0;
    float lowSun = isSun ? 1 - smoothstep(0.08, 0.50, frame.sunDirection.y) : 0;
    float scattering = isSun ? lerp(NOON_SCATTERING, LOW_SUN_SCATTERING, lowSun) : NIGHT_SCATTERING;
    scattering *= frame.biomeHaze * (1 + RAIN_GAIN * frame.rainLevel);
    if (underwater)
        scattering = WATER_SCATTERING;

    // Looking along the rays shows them best, and the sky overhead hardly at all.
    float cosAngle = dot(direction, frame.lightDirection);
    float phase = lerp(forwardScattering(cosAngle, 0.15), forwardScattering(cosAngle, 0.68), 0.55);
    float horizon = underwater ? 1 : exp(-2.2 * max(direction.y, 0));
    float3 light = directRadiance() * scattering * phase * horizon;
    light *= lerp(1, LOW_SUN_TINT, lowSun);
    if (underwater)
        light *= lerp(0.2, frame.underwaterColor / max3(frame.underwaterColor.r, frame.underwaterColor.g, 0.1), 0.6);

    float density = 0;
    for (uint i = 0; i < SHAFT_STEPS; i++)
    {
        MarchStep step = MarchStep(i, SHAFT_STEPS, jitter, range, 1.6);
        float3 origin = frame.eye + direction * step.distance;
        if (isOccluded(query, origin, frame.lightDirection, MAX_DISTANCE, MASK_OPAQUE | MASK_SHADOW_ONLY))
            continue;

        float3 position = worldPosition(direction, step.distance);
        float local = step.length;
        if (underwater)
            local *= underwaterBeams(position) * exp(-step.distance / 24);
        else if (frame.lightshaftSmoke != 0)
            local *= smoke(position, step.distance);
        density += local;
    }
    return light * density;
}

// Light that the air between `start` and `end` of a camera ray scatters of an emitter's, unless something shades it. The
// average over all `noise` is exact: it picks a point `along` the ray more often the nearer it is to the emitter, so
// that only the smooth rest of the light is left to chance.
float3 emitterGlow(Emitter emitter, float3 direction, float start, float end, float noise, out float along)
{
    float3 toEmitter = emitter.position - frame.eye;
    float closest = dot(toEmitter, direction);
    float radius = max(emitter.radius, GLOW_MIN_RADIUS);
    float offsetSquared = max(dot(toEmitter, toEmitter) - closest * closest, 0);
    float width = sqrt(offsetSquared + radius * radius);
    float startAngle = atan((start - closest) / width);
    float endAngle = atan((end - closest) / width);
    along = clamp(closest + width * tan(lerp(startAngle, endAngle, noise)), start, end);

    float beside = along - closest;
    float relative = (offsetSquared + beside * beside) / (emitter.range * emitter.range);
    float window = saturate(1 - relative * relative);
    float nearness = saturate(1 - along / GLOW_RANGE);
    float fade = smoothstep(0.5, 6, along) * nearness * nearness;
    return emitter.radiance * frame.blockLightIntensity * window * window * fade
        * ((endAngle - startAngle) / width) * GLOW_SCATTERING;
}

// The glow of all emitters along the part of a camera ray that lies in one cell of the light grid. `noise` should be
// spread evenly over neighbouring pixels.
float3 cellGlow(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, float start, float end, float2 noise,
                inout Random random)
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
            float3 glow = emitterGlow(emitter, direction, start, end, frac(noise.y + index * GOLDEN), along)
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
        if (!isShaded(query, origin, chosenKey, chosen, chosen.samplePoint(random.next2())))
            cellSum += glowSum;
    }
    return cellSum * lightGridCoverage(middle);
}

// The colored glow of the air around emissive blocks. Goes from cell to cell of the light grid, so that each light is
// only looked for where it reaches.
float3 coloredLightFog(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, float distance, float2 noise,
                       inout Random random)
{
    float range = min(distance, GLOW_RANGE);
    // Never parallel to the sides of a cell.
    float3 slope = select(abs(direction) < 1e-4, 1e-4, direction);
    float3 fromCorner = frame.eye - frame.lightGridOrigin;

    float3 glow = 0;
    float start = 0;
    for (uint i = 0; i < GLOW_MAX_CELLS && start < range; i++)
    {
        float3 cell = floor((fromCorner + slope * (start + 1e-2)) / CELL_BLOCKS);
        float3 exits = ((cell + step(0, slope)) * CELL_BLOCKS - fromCorner) / slope;
        float end = min(max(min3(exits.x, exits.y, exits.z), start + 1e-2), range);
        glow += cellGlow(query, direction, start, end, frac(noise + i * GOLDEN), random);
        start = end;
    }

    if (hasHeldLight())
    {
        float along;
        Emitter held = heldEmitter();
        float3 heldGlow = emitterGlow(held, direction, 0, range, noise.y, along) * HELD_GLOW;
        if (!isShaded(query, frame.eye + direction * along, HELD_KEY, held, held.position))
            glow += heldGlow;
    }
    if (frame.dimension == DIM_NETHER)
        glow *= NETHER_GLOW;
    return glow / (1 + luminance(glow) / GLOW_LIMIT);
}

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 texel : SV_DispatchThreadID)
{
    uint2 pixel = texel * VOLUMETRIC_DIVISOR;
    if (any(pixel >= frame.size))
        return;

    float3 direction = cameraRay(pixel);
    float viewZ = viewZImage[pixel];
    float distance = viewZ == SKY_VIEW_Z ? MAX_DISTANCE : rayDistance(direction, viewZ);
    // Under water, what lies behind the next translucent surface is usually air.
    float translucentDistance = translucentAddImage[pixel].a;
    if (frame.cameraMedium == MEDIUM_WATER && translucentDistance > 0)
        distance = min(distance, translucentDistance);

    float2 noise = spatiotemporalNoise(texel, frame.frameIndex);
    Random random = Random(texel, frame.frameIndex, RANDOM_STREAM);
    RayQuery<RAY_FLAG_NONE> query;

    float3 light = 0;
    float transmittance = 1;
    if (frame.volumetricLight != 0)
    {
        switch (frame.dimension)
        {
        case DIM_NETHER:
            float4 storm = netherStorm(direction, distance, noise.x);
            light = storm.rgb;
            transmittance = storm.a;
            break;
        case DIM_END:
            light = endBeams(direction, distance, noise.x) * frame.volumetricIntensity;
            break;
        default:
            if (frame.lightStrength > 0)
                light = lightshafts(query, direction, distance, noise.x) * frame.volumetricIntensity;
            break;
        }
    }
    // Half of the storm is in front of the glow on average.
    if (frame.coloredLightFog != 0)
    {
        light += coloredLightFog(query, direction, distance, noise, random) * sqrt(transmittance)
            * frame.volumetricIntensity;
    }

    volumetricsOutput[texel] = float4(light * (1 - frame.blindness), transmittance);
}
